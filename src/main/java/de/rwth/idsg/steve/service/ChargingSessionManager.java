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
///*
// * SteVe - SteckdosenVerwaltung - https://github.com/steve-community/steve
// * Copyright (C) 2013-2025 SteVe Community Team
// * All Rights Reserved.
// *
// * This program is free software: you can redistribute it and/or modify
// * it under the terms of the GNU General Public License as published by
// * the Free Software Foundation, either version 3 of the License, or
// * (at your option) any later version.
// *
// * This program is distributed in the hope that it will be useful,
// * but WITHOUT ANY WARRANTY; without even the implied warranty of
// * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
// * GNU General Public License for more details.
// *
// * You should have received a copy of the GNU General Public License
// * along with this program.  If not, see <https://www.gnu.org/licenses/>.
// */
package de.rwth.idsg.steve.service;

import de.rwth.idsg.steve.ocpp.ChargePointService16_InvokerImpl;
import de.rwth.idsg.steve.ocpp.OcppCallback;
import de.rwth.idsg.steve.ocpp.OcppTransport;
import de.rwth.idsg.steve.ocpp.OcppVersion;
import de.rwth.idsg.steve.ocpp.task.RemoteStartTransactionTask;
import de.rwth.idsg.steve.ocpp.task.RemoteStopTransactionTask;
import de.rwth.idsg.steve.ocpp.ws.data.OcppJsonError;
import de.rwth.idsg.steve.repository.dto.ChargePointSelect;
import de.rwth.idsg.steve.service.dto.Contents;
import de.rwth.idsg.steve.web.dto.ocpp.RemoteStartTransactionParams;
import de.rwth.idsg.steve.web.dto.ocpp.RemoteStopTransactionParams;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import java.util.Collections;


@Service
public class ChargingSessionManager {

    @Autowired
    private ChargePointService16_InvokerImpl cpsImpl;
    @Autowired
    private ChargingSessionManager chargingServiceup;
    @Autowired
    private ChargePointHelperService chargePointHelperService;
    @Autowired
    private NewScheudleCharge newScheudleCharge;
    @Autowired
    private ManuallyStopTransaction manuallyStopTransaction;

    public void startSession(String chargeBoxId, int connectorId, String idTag) {
        boolean isOnline = chargePointHelperService.isOnline(chargeBoxId);
        if (!isOnline) {
            newScheudleCharge.sendUserAlert(idTag,
                    new Contents("Cannot start scheduled charging. The device is offline."));
            return;
        }
        RemoteStartTransactionParams params = new RemoteStartTransactionParams();
        params.setIdTag(idTag);
        params.setConnectorId(connectorId);

        ChargePointSelect cp = new ChargePointSelect(OcppTransport.JSON, chargeBoxId);
        RemoteStartTransactionTask task = new RemoteStartTransactionTask(OcppVersion.V_16, params);

        task.addCallback(new OcppCallback<String>() {
            @Override
            public void success(String cbId, String response) {
                if ("Accepted".equalsIgnoreCase(response)) {
                    newScheudleCharge.sendUserAlert(idTag,
                            new Contents("Charging session started successfully."));
                } else {
                    newScheudleCharge.sendUserAlert(idTag,
                            new Contents("Remote start rejected by the charge point."));
                }
            }
            @Override
            public void success(String cbId, OcppJsonError error) {
                newScheudleCharge.sendUserAlert(idTag,
                        new Contents("Remote start returned JSON error."));
            }
            @Override
            public void failed(String cbId, Exception e) {
                newScheudleCharge.sendUserAlert(idTag,
                        new Contents("Remote start failed: " + e.getMessage()));
            }
        });
        cpsImpl.remoteStartTransaction(cp, task, idTag, connectorId);
    }

    public void stopSession(String chargeBoxId, int connectorId, Integer transactionId, String idtag) {
        ChargePointSelect cps = new ChargePointSelect(OcppTransport.JSON, chargeBoxId);

        RemoteStopTransactionParams params = new RemoteStopTransactionParams();
        params.setTransactionId(transactionId);
        params.setChargePointSelectList(Collections.singletonList(cps));

        RemoteStopTransactionTask task = new RemoteStopTransactionTask(OcppVersion.V_16, params) {
            @Override
            public ocpp.cp._2015._10.RemoteStopTransactionRequest getOcpp16Request() {
                ocpp.cp._2015._10.RemoteStopTransactionRequest req = new ocpp.cp._2015._10.RemoteStopTransactionRequest();
                req.setTransactionId(params.getTransactionId());
                return req;
            }
        };
        manuallyStopTransaction.manuallyStopTransaction(chargeBoxId,transactionId,"Scheduled Stop ");
        newScheudleCharge.sendUserAlert(idtag, new Contents("Schedule completed successfully."));
    }
}
