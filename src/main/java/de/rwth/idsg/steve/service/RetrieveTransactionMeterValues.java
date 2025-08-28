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

import de.rwth.idsg.steve.service.dto.TransactionMeterValues;
import ocpp.cs._2015._10.MeterValue;
import ocpp.cs._2015._10.SampledValue;
import org.joda.time.DateTime;
import org.jooq.DSLContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;

import static jooq.steve.db.Tables.TRANSACTION_METER_VALUES;
import static jooq.steve.db.tables.Connector.CONNECTOR;
import static jooq.steve.db.tables.TransactionStart.TRANSACTION_START;

@Service
public class RetrieveTransactionMeterValues {

    @Autowired
    private DSLContext dslContext;
    @Autowired
    private ManuallyStopTransaction manuallyStopTransaction;
    @Autowired
    private TariffCalculation tariffCalculation;

    public TransactionMeterValues buildTransactionMeterValues(List<MeterValue> list, int connectorPk, Integer transactionId) {

        String chargeBoxId = dslContext.select(CONNECTOR.CHARGE_BOX_ID)
                .from(CONNECTOR)
                .where(CONNECTOR.CONNECTOR_PK.eq(connectorPk))
                .fetchOne(CONNECTOR.CHARGE_BOX_ID);

        String idTag = dslContext.select(TRANSACTION_START.ID_TAG)
                .from(TRANSACTION_START)
                .where(TRANSACTION_START.TRANSACTION_PK.eq(transactionId))
                .fetchOne(TRANSACTION_START.ID_TAG);


        TransactionMeterValues transactionMeterValues = new TransactionMeterValues();
        transactionMeterValues.setConnectorPk(connectorPk);
        transactionMeterValues.setTransactionPk(transactionId);
        transactionMeterValues.setChargeBoxId(chargeBoxId);
        transactionMeterValues.setOcppTagPk(idTag);
        for (MeterValue meterValue : list) {
            for (SampledValue sampledValue : meterValue.getSampledValue()) {
                String measurand = sampledValue.isSetMeasurand() ? sampledValue.getMeasurand().value() : null;
                String valueStr = sampledValue.getValue();
                if (measurand != null && valueStr != null) {
                    try {
                        double value = Double.parseDouble(valueStr);

                        switch (measurand) {
                            case "Voltage":
                                transactionMeterValues.setVoltage(value);
                                break;
                            case "Power.Active.Import":
                                transactionMeterValues.setPower(value);
                                break;
                            case "Energy.Active.Import.Register":
                                transactionMeterValues.setEnergy(value);
                                break;
                            case "SoC":
                                transactionMeterValues.setSoc(value);
                                break;
                            case "Power.Offered":
                                transactionMeterValues.setCurrent(value);
                            default:

                                break;
                        }
                    } catch (NumberFormatException e) {
                        e.printStackTrace();
                    }
                }
            }
        }
        Double lastEnergy = dslContext.select(TRANSACTION_METER_VALUES.ENERGY)
                .from(TRANSACTION_METER_VALUES)
                .where(
                        TRANSACTION_METER_VALUES.CHARGE_BOX_ID.eq(chargeBoxId)
                                .and(TRANSACTION_METER_VALUES.CONNECTOR_PK.eq(connectorPk))
                                .and(TRANSACTION_METER_VALUES.TRANSACTION_PK.ne(transactionId)) // exclude current
                )
                .orderBy(TRANSACTION_METER_VALUES.EVENT_TIMESTAMP.desc())
                .limit(1)
                .fetchOne(TRANSACTION_METER_VALUES.ENERGY);

        DateTime latestTimestamp = null;
        for (MeterValue mv : list) {
            latestTimestamp = mv.getTimestamp();
        }
        if (latestTimestamp != null && lastEnergy != null) {
            tariffCalculation.checkWalletBalance(chargeBoxId, idTag, latestTimestamp, transactionMeterValues.getEnergy(), transactionId, connectorPk);
        }


        dslContext.insertInto(TRANSACTION_METER_VALUES)
                .set(TRANSACTION_METER_VALUES.TRANSACTION_PK, transactionMeterValues.getTransactionPk())
                .set(TRANSACTION_METER_VALUES.CONNECTOR_PK, transactionMeterValues.getConnectorPk())
                .set(TRANSACTION_METER_VALUES.VOLTAGE, transactionMeterValues.getVoltage())
                .set(TRANSACTION_METER_VALUES.POWER, transactionMeterValues.getPower())
                .set(TRANSACTION_METER_VALUES.ENERGY, transactionMeterValues.getEnergy())
                .set(TRANSACTION_METER_VALUES.SOC, transactionMeterValues.getSoc())
                .set(TRANSACTION_METER_VALUES.CURRENT, transactionMeterValues.getCurrent())
                .set(TRANSACTION_METER_VALUES.OCPP_TAG_ID, transactionMeterValues.getOcppTagPk())
                .set(TRANSACTION_METER_VALUES.CHARGE_BOX_ID, transactionMeterValues.getChargeBoxId())

                .execute();

        return transactionMeterValues;
    }

}
