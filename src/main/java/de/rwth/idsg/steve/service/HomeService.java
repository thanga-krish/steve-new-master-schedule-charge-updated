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

import de.rwth.idsg.steve.ocpp.OcppVersion;
import de.rwth.idsg.steve.ocpp.ws.ocpp16.Ocpp16WebSocketEndpoint;
import de.rwth.idsg.steve.repository.dto.ChargePoint;
import de.rwth.idsg.steve.repository.dto.ConnectorStatus;
import de.rwth.idsg.steve.repository.impl.ChargePointRepositoryImpl;
import de.rwth.idsg.steve.web.dto.OcppJsonStatus;
import org.joda.time.DateTime;
import org.joda.time.Duration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

@Service
public class HomeService {

    @Autowired
    private ChargePointRepositoryImpl chargePointRepository;

    @Autowired
    private ChargePointHelperService chargePointHelperService;

    @Autowired
    private Ocpp16WebSocketEndpoint ocpp16WebSocketEndpoint;

    public List<OcppJsonStatus> onlineChargePoint() {
        List<OcppJsonStatus> allStatuses = this.chargePointHelperService.getOcppJsonStatus();
        Map<String, OcppJsonStatus> uniqueMap = new LinkedHashMap<>();

        for (OcppJsonStatus status : allStatuses) {
            uniqueMap.putIfAbsent(status.getChargeBoxId(), status);
        }

        return new ArrayList<>(uniqueMap.values());
    }


    public List<ConnectorStatus> findCConnectedChargeBoxConnectors(List<ConnectorStatus> connectorStatusList) {
        List<OcppJsonStatus> online = chargePointHelperService.getOcppJsonStatus();

        Set<String> onlineChargeBoxIds = online.stream()
                .map(OcppJsonStatus::getChargeBoxId)
                .collect(Collectors.toSet());

        return connectorStatusList.stream()
                .filter(cs -> onlineChargeBoxIds.contains(cs.getChargeBoxId()))
                .collect(Collectors.toList());
    }


    public List<OcppJsonStatus> offlineChargePointFind() {
        List<ChargePoint.Overview> overviewList = chargePointRepository.getChargePointDetails();
        List<OcppJsonStatus> online = chargePointHelperService.getOcppJsonStatus();


        Set<String> onlineIds = online.stream()
                .map(OcppJsonStatus::getChargeBoxId)
                .collect(Collectors.toSet());

        return overviewList.stream()
                .filter(overview -> !onlineIds.contains(overview.getChargeBoxId()))
                .map(overview -> {
                    DateTime connectedSinceDT = overview.getLastHeartbeatTimestampDT();
                    String connectedSinceStr = connectedSinceDT != null
                            ? connectedSinceDT.toString("yyyy-MM-dd HH:mm:ss")
                            : null;

                    String connectionDuration = getDurationString(connectedSinceDT);

                    return OcppJsonStatus.builder()
                            .chargeBoxPk(overview.getChargeBoxPk())
                            .chargeBoxId(overview.getChargeBoxId())
                            .connectedSince(connectedSinceStr)
                            .connectionDuration(connectionDuration)
                            .connectedSinceDT(connectedSinceDT)
                            .version(OcppVersion.V_16)
                            .build();
                })
                .collect(Collectors.toList());
    }


    private String getDurationString(DateTime connectedSince) {
        if (connectedSince == null) return null;
        Duration duration = new Duration(connectedSince, DateTime.now());

        long hours = duration.getStandardHours();
        long minutes = duration.getStandardMinutes() % 60;
        long seconds = duration.getStandardSeconds() % 60;

        return String.format("%02d:%02d:%02d", hours, minutes, seconds);
    }


}
