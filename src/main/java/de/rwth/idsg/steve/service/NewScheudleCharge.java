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
import de.rwth.idsg.steve.service.dto.*;
import lombok.extern.slf4j.Slf4j;
import org.jooq.DSLContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.time.LocalDate;
import java.util.List;
import static jooq.steve.db.Tables.*;
import static jooq.steve.db.Tables.CONNECTOR_STATUS;
import static org.jooq.impl.DSL.*;

@Slf4j
@Service
public class NewScheudleCharge {

    @Autowired
    private DSLContext ctx;
    @Autowired
    private RestTemplate restTemplate;
    @Autowired
    private ChargePointService16_InvokerImpl cpsImpl;
    @Autowired
    private ChargingSessionManager chargingSessionManager;
    @Autowired
    private ChargePointHelperService chargePointHelperService;

    private final ExecutorService executor = Executors.newFixedThreadPool(20);
    private final Map<String, String> lastScheduleTimes = new ConcurrentHashMap<>();
    private final Set<String> triggeredSchedules = ConcurrentHashMap.newKeySet();
    private final Set<String> sentReminders = ConcurrentHashMap.newKeySet();

    @Scheduled(fixedRate = 1000)
    public void checkScheduledCharging() {
        List<ScheduleChargingAPI> schedules = fetchScheduledChargingFromDb();

        ZonedDateTime nowUtc = ZonedDateTime.now(ZoneOffset.UTC).withNano(0);
        ZonedDateTime todayIst = ZonedDateTime.now(ZoneId.of("Asia/Kolkata"));

        for (ScheduleChargingAPI schedule : schedules) {
            boolean isStart = Boolean.TRUE.equals(schedule.getIs_start());
            String uniqueKey = schedule.getStart_time() + "-" +
                    schedule.getEnd_time() + "-" +
                    schedule.getCharge_box_id() + "-" +
                    schedule.getConnector_id();

            String version = schedule.getStart_time() + "-" +
                    schedule.getEnd_time() + "-" +
                    schedule.getIs_routine() + "-" +
                    schedule.getIs_start() + "-" +
                    schedule.getCharge_box_id() + "-" +
                    schedule.getConnector_id();

            String oldVersion = lastScheduleTimes.get(uniqueKey);
            boolean reminderAlreadySent = isReminderSent(schedule.getId());
            if (!reminderAlreadySent) {
                if (oldVersion == null || !oldVersion.equals(version)) {
                    executor.submit(() -> sendReminder(schedule));
                    lastScheduleTimes.put(uniqueKey, version);
                    markReminderSent(schedule.getId());
                }
            }
            ZonedDateTime startUtc;
            ZonedDateTime endUtc;

            try {
                DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

                if (!isStart) {
                    LocalDateTime startLocal = LocalDateTime.parse(schedule.getStart_time(), formatter);
                    LocalDateTime endLocal = LocalDateTime.parse(schedule.getEnd_time(), formatter);

                    ZonedDateTime startIst = startLocal.atZone(ZoneId.of("Asia/Kolkata"));
                    ZonedDateTime endIst = endLocal.atZone(ZoneId.of("Asia/Kolkata"));

                    startUtc = startIst.withZoneSameInstant(ZoneOffset.UTC);
                    endUtc = endIst.withZoneSameInstant(ZoneOffset.UTC);

                    if (endUtc.isBefore(nowUtc)) continue;
                } else if (isStart && schedule.getIs_routine() != null) {
                    Set<WeekDay> routineDays = schedule.getRoutineDaysEnum();
                    WeekDay today = WeekDay.valueOf(todayIst.getDayOfWeek().name());
                    if (!routineDays.contains(today)) continue;

                    LocalDateTime startDb = LocalDateTime.parse(schedule.getStart_time(), formatter);
                    LocalDateTime endDb = LocalDateTime.parse(schedule.getEnd_time(), formatter);

                    LocalTime startTime = startDb.toLocalTime();
                    LocalTime endTime = endDb.toLocalTime();

                    ZonedDateTime startIst = todayIst.withHour(startTime.getHour())
                            .withMinute(startTime.getMinute())
                            .withSecond(0)
                            .withNano(0);

                    ZonedDateTime endIst = todayIst.withHour(endTime.getHour())
                            .withMinute(endTime.getMinute())
                            .withSecond(0)
                            .withNano(0);

                    if (endIst.isBefore(startIst)) endIst = endIst.plusDays(1);

                    startUtc = startIst.withZoneSameInstant(ZoneOffset.UTC);
                    endUtc = endIst.withZoneSameInstant(ZoneOffset.UTC);

                    if (endUtc.isBefore(nowUtc)) continue;
                } else {
                    continue;
                }
            } catch (Exception e) {
                e.printStackTrace();
                continue;
            }

            ZonedDateTime reminderTime = startUtc.minusMinutes(30);
            String preStartReminderKey = uniqueKey + "-preStartReminder";

            if (!sentReminders.contains(preStartReminderKey) &&
                    nowUtc.isAfter(reminderTime) &&
                    nowUtc.isBefore(startUtc)) {
                executor.submit(() -> sendReminder(schedule));
                sentReminders.add(preStartReminderKey);
            }
            if (!triggeredSchedules.contains(uniqueKey) &&
                    !nowUtc.isBefore(startUtc) && nowUtc.isBefore(endUtc)) {
                executor.submit(() -> {
                    startDevice(schedule);
                });
                triggeredSchedules.add(uniqueKey);
            }
            if (triggeredSchedules.contains(uniqueKey) && !nowUtc.isBefore(endUtc)) {
                executor.submit(() -> stopDevice(schedule));
                triggeredSchedules.remove(uniqueKey);
            }
        }
    }

    public String startDevice(ScheduleChargingAPI schedule) {
        try {
            int connectorId = schedule.getConnector_id();
            String status = getConnectorStatus(schedule.getCharge_box_id(), connectorId);

            Contents contents = null;
            switch (status) {
                case "Preparing" -> {
                    chargingSessionManager.startSession(schedule.getCharge_box_id(), connectorId, schedule.getIdtag());
                }
                case "Available" -> contents = new Contents("The charger is online and ready. Please connect your vehicle to begin charging.");
                case "Finishing" -> contents = new Contents("The charger has just finished a previous session. Please wait a moment before starting a new charge.");
                case "Unavailable" -> contents = new Contents("The charger is currently unavailable. Please check the device or try again later.");
                default -> contents = new Contents("The charger’s status could not be determined. Please verify the device before proceeding.");
            }
            if (contents != null) {
                sendUserAlert(schedule.getIdtag(), contents);
            }
            return status;
        } catch (Exception e) {
            log.error(e.getMessage());
            return null;
        }
    }

    private void stopDevice(ScheduleChargingAPI schedule) {
        try {
            int connectorId = schedule.getConnector_id();
            String idtag = schedule.getIdtag();
            Integer transactionId = ctx.select(TRANSACTION_START.TRANSACTION_PK)
                    .from(TRANSACTION_START)
                    .join(CONNECTOR)
                    .on(TRANSACTION_START.CONNECTOR_PK.eq(CONNECTOR.CONNECTOR_PK))
                    .where(CONNECTOR.CHARGE_BOX_ID.eq(schedule.getCharge_box_id()))
                    .and(TRANSACTION_START.ID_TAG.eq(schedule.getIdtag()))
                    .andNotExists(
                            selectOne().from(TRANSACTION_STOP)
                                    .where(TRANSACTION_STOP.TRANSACTION_PK.eq(TRANSACTION_START.TRANSACTION_PK))
                    )
                    .orderBy(TRANSACTION_START.START_TIMESTAMP.desc())
                    .limit(1)
                    .fetchOneInto(Integer.class);

            if (transactionId != null) {
                chargingSessionManager.stopSession(schedule.getCharge_box_id(), connectorId, transactionId, idtag);
            } else {
                log.warn("No active transaction found for {} - {}", schedule.getCharge_box_id(), connectorId);
            }
        } catch (Exception e) {
            log.error("Error stopping session for {} - {}", schedule.getCharge_box_id(), schedule.getConnector_id(), e);
        }
    }

    private String getConnectorStatus(String chargeBoxId, int connectorId) {
        Integer connectorPk = ctx.select(CONNECTOR.CONNECTOR_PK)
                .from(CONNECTOR)
                .where(CONNECTOR.CHARGE_BOX_ID.eq(chargeBoxId))
                .and(CONNECTOR.CONNECTOR_ID.eq(connectorId))
                .fetchOneInto(Integer.class);

        if (connectorPk == null) return null;

        return ctx.select(CONNECTOR_STATUS.STATUS)
                .from(CONNECTOR_STATUS)
                .where(CONNECTOR_STATUS.CONNECTOR_PK.eq(connectorPk))
                .orderBy(CONNECTOR_STATUS.STATUS_TIMESTAMP.desc())
                .limit(1)
                .fetchOneInto(String.class);
    }

    private boolean isReminderSent(Long scheduleId) {
        org.joda.time.DateTime ts = ctx.select(SCHEDULE_CHARGING.LAST_NOTIFICATION_SENT)
                .from(SCHEDULE_CHARGING)
                .where(SCHEDULE_CHARGING.ID.eq(scheduleId))
                .fetchOne(SCHEDULE_CHARGING.LAST_NOTIFICATION_SENT);
        return ts != null;
    }

    private void markReminderSent(Long scheduleId) {
        ctx.update(SCHEDULE_CHARGING)
                .set(SCHEDULE_CHARGING.LAST_NOTIFICATION_SENT, new org.joda.time.DateTime())
                .where(SCHEDULE_CHARGING.ID.eq(scheduleId))
                .execute();
    }

    private void sendReminder(ScheduleChargingAPI schedule) {
        boolean isOnline = chargePointHelperService.isOnline(schedule.getCharge_box_id());
        String msg;

        if (!isOnline) {
            msg = String.format("Your charging session is scheduled from %s to %s, but the device is currently offline. Please turn on the device to start charging.",
                    schedule.getStart_time(), schedule.getEnd_time()
            );
        } else {
            int connectorId = schedule.getConnector_id();
            String status = getConnectorStatus(schedule.getCharge_box_id(), connectorId);
            if (!"Preparing".equalsIgnoreCase(status)) {
                msg = String.format("Your charging session is scheduled from %s to %s. Please connect the charger to your vehicle to begin charging.",
                        schedule.getStart_time(), schedule.getEnd_time());
            } else {
                msg = String.format("Your charging session is scheduled from %s to %s. The charger is ready to start when your vehicle is connected.",
                        schedule.getStart_time(), schedule.getEnd_time());
            }
        }
        sendUserAlert(schedule.getIdtag(), new Contents(msg));
    }

    public void sendUserAlert(String idTag, Contents contents) {
        try {
            Filter filter = new Filter("tag", "idTag", "=", "12345");

            NotificationPayload payload = new NotificationPayload();
            payload.setApp_id("cc37d72a-cf45-40f6-97c4-d5e91ae0a0c6");
            payload.setFilters(Collections.singletonList(filter));
            payload.setHeading(new Heading("Alert!"));
            payload.setContents(contents);

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set("Authorization", "Basic os_v2_app_zq35okwpivapnf6e2xurvyfayz5qhwv7o7subv42ua5zplqcfzq2csqcq7dolpy3gmoj6dk52hljxmdplgdpoknh5w4wgxif2e3zhia");

            HttpEntity<NotificationPayload> entity = new HttpEntity<>(payload, headers);
            String url = "https://onesignal.com/api/v1/notifications";
            restTemplate.postForObject(url, entity, String.class);

        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public List<ScheduleChargingAPI> fetchScheduledChargingFromDb() {
        LocalDate today = LocalDate.now();

        List<ScheduleChargingAPI> schedules = ctx.select(
                        SCHEDULE_CHARGING.ID,
                        SCHEDULE_CHARGING.IDTAG,
                        SCHEDULE_CHARGING.CHARGE_BOX_ID,
                        SCHEDULE_CHARGING.CONNECTOR_ID,
                        SCHEDULE_CHARGING.START_TIME,
                        SCHEDULE_CHARGING.END_TIME,
                        SCHEDULE_CHARGING.IS_START,
                        SCHEDULE_CHARGING.IS_ROUTINE
                )
                .from(SCHEDULE_CHARGING)
                .where(SCHEDULE_CHARGING.START_TIME.cast(LocalDate.class).eq(today))
                .fetch(record -> {
                    ScheduleChargingAPI schedule = new ScheduleChargingAPI();

                    schedule.setId(record.get(SCHEDULE_CHARGING.ID));
                    schedule.setIdtag(record.get(SCHEDULE_CHARGING.IDTAG));
                    schedule.setCharge_box_id(record.get(SCHEDULE_CHARGING.CHARGE_BOX_ID));
                    schedule.setConnector_id(record.get(SCHEDULE_CHARGING.CONNECTOR_ID));
                    org.joda.time.DateTime startDt = record.get(SCHEDULE_CHARGING.START_TIME, org.joda.time.DateTime.class);
                    org.joda.time.DateTime endDt   = record.get(SCHEDULE_CHARGING.END_TIME, org.joda.time.DateTime.class);
                    org.joda.time.format.DateTimeFormatter formatter = org.joda.time.format.DateTimeFormat.forPattern("yyyy-MM-dd HH:mm:ss");
                    schedule.setStart_time(startDt != null ? formatter.print(startDt) : null);
                    schedule.setEnd_time(endDt != null ? formatter.print(endDt) : null);
                    schedule.setIs_routine(record.get(SCHEDULE_CHARGING.IS_ROUTINE));
                    schedule.setIs_start(record.get(SCHEDULE_CHARGING.IS_START));
                    return schedule;
                });
        return schedules;
    }
}