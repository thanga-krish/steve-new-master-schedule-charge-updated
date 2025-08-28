/*
 * SteVe - SteckdosenVerwaltung - https://github.com/steve-community/steve
 * Copyright (C) 2013-2025 SteVe Community Team
 * All Rights Reserved.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package de.rwth.idsg.steve.service;

import de.rwth.idsg.steve.externalconfig.WalletResponse;
import de.rwth.idsg.steve.service.dto.Tariff;
import de.rwth.idsg.steve.service.dto.TariffResponse;
import lombok.extern.slf4j.Slf4j;
import org.joda.time.DateTime;
import org.joda.time.DateTimeZone;
import org.joda.time.LocalTime;
import org.joda.time.format.DateTimeFormat;
import org.joda.time.format.DateTimeFormatter;
import org.jooq.DSLContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static jooq.steve.db.Tables.OCPP_TAG_ACTIVITY;
import static jooq.steve.db.tables.TransactionMeterValues.TRANSACTION_METER_VALUES;
import static jooq.steve.db.tables.TransactionStart.TRANSACTION_START;
import static jooq.steve.db.tables.Connector.CONNECTOR;

@Slf4j
@Service

public class TariffCalculation {

    private static final String TARIFF_API_URL = "http://15.207.37.132/test/tod.php?charger_id=";
    private static final String WALLET_API_URL = "http://15.207.37.132/auto_charge/auto.php?idtag=";
    private static final DateTimeFormatter TIME_ONLY_FORMATTER = DateTimeFormat.forPattern("HH:mm:ss");
    private static final DateTimeZone IST = DateTimeZone.forID("Asia/Kolkata");

    private final Map<String, Map<Integer, Double>> userTransactionCosts = new ConcurrentHashMap<>();

    private final Map<String, Double> userWalletBalances = new ConcurrentHashMap<>();

    @Autowired
    private ManuallyStopTransaction manuallyStopTransaction;
    @Autowired
    private DSLContext dslContext;
    @Autowired
    private RestTemplate restTemplate;

    /**
     * Called every 30 sec with new meter values.
     */
    public void checkWalletBalance(String chargePoint, String idTag, DateTime utcTime,
                                   double energy, Integer transactionId, Integer connectorPk) {

        double unitFare = getUnitFareFromUtcTime(chargePoint, utcTime);
        double previousEnergy = retrieveCurrentTransactionPreviewsEnergy(connectorPk, transactionId);

        // Calculate delta energy since last reading
        if (previousEnergy >= energy) {
            energy = 0.0;
        } else {
            energy -= previousEnergy;
        }

        double consumedKWH = energy / 1000;
        double unitCost = consumedKWH * unitFare;
        double gstCost = unitCost * 0.18;
        double consumedAmount = unitCost + gstCost;

        userTransactionCosts
                .computeIfAbsent(idTag, k -> new ConcurrentHashMap<>())
                .merge(transactionId, consumedAmount, Double::sum);


        double totalActiveCost = userTransactionCosts.get(idTag).values().stream()
                .mapToDouble(Double::doubleValue)
                .sum();

        double walletBalance = retrieveUserWalletAmount(idTag);

        if (walletBalance < totalActiveCost + consumedAmount) {
            manuallyStopTransaction.manuallyStopTransaction(chargePoint, transactionId, "Low Wallet");
            getTransactionIdFromIdTags(idTag);
            finalizeTransactionCost(idTag, transactionId);
        }
    }

    /**
     * Called on remote stop request.
     */
    public void handleRemoteStop(String idTag, Integer transactionId) {
        finalizeTransactionCost(idTag, transactionId);
    }

    /**
     * Finalizes a transaction — deducts final cost from wallet and removes from active map.
     */
    private void finalizeTransactionCost(String idTag, Integer transactionId) {
        Map<Integer, Double> txMap = userTransactionCosts.get(idTag);
        if (txMap != null) {
            Double cost = txMap.remove(transactionId);
            if (txMap.isEmpty()) {
                userTransactionCosts.remove(idTag);
            }
            if (cost != null && cost > 0) {
                double currentBalance = userWalletBalances.getOrDefault(idTag, 0.0);
                double newBalance = currentBalance - cost;
                userWalletBalances.put(idTag, newBalance);
                log.info("Transaction {} ended for {}. Deducted {}. New balance: {}",
                        transactionId, idTag, cost, newBalance);
            }
        }
    }

    /**
     * Sets/updates wallet balance in memory.
     */


    private double getUnitFareFromUtcTime(String chargerId, DateTime utcTime) {
        LocalTime istTime = utcTime.withZone(IST).toLocalTime();
        TariffResponse tariffResponse = fetchTariffResponse(chargerId);

        for (Tariff tariff : tariffResponse.getTariffs()) {
            if (isInTimeRange(istTime, tariff.getStart_time(), tariff.getEnd_time())) {
                return tariff.getUnit_fare();
            }
        }
        throw new RuntimeException("No matching tariff found for time: " + istTime);
    }


    private TariffResponse fetchTariffResponse(String chargerId) {
        try {
            String url = TARIFF_API_URL + chargerId;
            TariffResponse response = restTemplate.getForObject(url, TariffResponse.class);

            if (response == null || response.getTariffs() == null || response.getTariffs().isEmpty()) {
                throw new RuntimeException("No tariff data for charger: " + chargerId);
            }
            return response;
        } catch (Exception e) {
            throw new RuntimeException("Failed to fetch tariff for charger: " + chargerId, e);
        }
    }

    private boolean isInTimeRange(LocalTime now, String startStr, String endStr) {
        LocalTime start = TIME_ONLY_FORMATTER.parseLocalTime(startStr);
        LocalTime end = TIME_ONLY_FORMATTER.parseLocalTime(endStr);

        if (end.isBefore(start)) {
            return now.isAfter(start) || now.isBefore(end);
        } else {
            return !now.isBefore(start) && now.isBefore(end);
        }
    }

    public String fetchCurrentlyChargingPointsForIdTag(Integer transactionId) {
        Integer connectorPk = dslContext
                .select(TRANSACTION_START.CONNECTOR_PK)
                .from(TRANSACTION_START)
                .where(TRANSACTION_START.TRANSACTION_PK.eq(transactionId))
                .fetchOne(TRANSACTION_START.CONNECTOR_PK);

        return dslContext
                .select(CONNECTOR.CHARGE_BOX_ID)
                .from(CONNECTOR)
                .where(CONNECTOR.CONNECTOR_PK.eq(connectorPk))
                .fetchOne(CONNECTOR.CHARGE_BOX_ID);
    }

    public Double retrieveStartEnergy(Integer transactionId) {
        return Optional.ofNullable(
                dslContext.select(TRANSACTION_START.START_VALUE)
                        .from(TRANSACTION_START)
                        .where(TRANSACTION_START.TRANSACTION_PK.eq(transactionId))
                        .fetchOneInto(Double.class)
        ).orElse(0.0);
    }

    public Double retrieveCurrentTransactionPreviewsEnergy(Integer connectorPk, Integer transactionPk) {
        Double lastEnergy = dslContext
                .select(TRANSACTION_METER_VALUES.ENERGY)
                .from(TRANSACTION_METER_VALUES)
                .where(TRANSACTION_METER_VALUES.CONNECTOR_PK.eq(connectorPk))
                .and(TRANSACTION_METER_VALUES.TRANSACTION_PK.eq(transactionPk))
                .orderBy(TRANSACTION_METER_VALUES.EVENT_TIMESTAMP.desc())
                .limit(1)
                .fetchOneInto(Double.class);

        return lastEnergy != null ? lastEnergy : retrieveStartEnergy(transactionPk);
    }

    private Double retrieveUserWalletAmount(String idTag) {
        try {
            String url = WALLET_API_URL + idTag;
            WalletResponse response = restTemplate.getForObject(url, WalletResponse.class);

            if (response == null) {
                throw new RuntimeException("No wallet data received for idTag: " + idTag);
            }
            return response.getWallet_amount();
        } catch (Exception e) {
            throw new RuntimeException("Failed to retrieve wallet for idTag: " + idTag, e);
        }
    }

    private void getTransactionIdFromIdTags(String idTag) {

        try {
            Long count = dslContext
                    .select(OCPP_TAG_ACTIVITY.ACTIVE_TRANSACTION_COUNT)
                    .from(OCPP_TAG_ACTIVITY)
                    .where(OCPP_TAG_ACTIVITY.ID_TAG.eq(idTag))
                    .fetchOne(OCPP_TAG_ACTIVITY.ACTIVE_TRANSACTION_COUNT);
            if (count > 0) {
                List<Integer> transactionIds = dslContext
                        .select(TRANSACTION_START.TRANSACTION_PK)
                        .from(TRANSACTION_START)
                        .where(TRANSACTION_START.ID_TAG.eq(idTag))
                        .orderBy(TRANSACTION_START.TRANSACTION_PK.desc())
                        .limit(count)
                        .fetchInto(Integer.class);

                for (Integer transactionId : transactionIds) {
                    String chargePoint = fetchCurrentlyChargingPointsForIdTag(transactionId);
                    manuallyStopTransaction.manuallyStopTransaction(chargePoint, transactionId, "Low Wallet");
                }
            }
        } catch (Exception e) {
            log.info("");
        }

    }

}
