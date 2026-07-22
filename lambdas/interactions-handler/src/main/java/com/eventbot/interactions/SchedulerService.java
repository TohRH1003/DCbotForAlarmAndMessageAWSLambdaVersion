package com.eventbot.interactions;

import software.amazon.awssdk.services.scheduler.SchedulerClient;
import software.amazon.awssdk.services.scheduler.model.*;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Wraps Amazon EventBridge Scheduler. Instead of polling a table every N seconds, each
 * reminder becomes its own schedule that invokes AlarmFirerFunction at exactly the right time:
 *  - one-time reminders use an at() expression and auto-delete themselves after firing
 *    (ActionAfterCompletion=DELETE), so there's nothing left to clean up on our side
 *  - daily reminders use a cron() expression evaluated in the server's configured timezone,
 *    so EventBridge itself handles the recurrence - no code needs to "reschedule" anything
 */
public class SchedulerService {

    private final SchedulerClient client;
    private final String targetLambdaArn;
    private final String schedulerRoleArn;
    private final String timezone;

    public SchedulerService(SchedulerClient client, String targetLambdaArn, String schedulerRoleArn, String timezone) {
        this.client = client;
        this.targetLambdaArn = targetLambdaArn;
        this.schedulerRoleArn = schedulerRoleArn;
        this.timezone = timezone;
    }

    public String createSchedule(String alarmId, long triggerEpochMillis, boolean daily, String payloadJson) {
        String scheduleName = "alarm-" + alarmId;

        String scheduleExpression = daily
                ? toDailyCronExpression(triggerEpochMillis)
                : toOneTimeAtExpression(triggerEpochMillis);

        CreateScheduleRequest.Builder request = CreateScheduleRequest.builder()
                .name(scheduleName)
                .scheduleExpression(scheduleExpression)
                .scheduleExpressionTimezone(timezone)
                .flexibleTimeWindow(FlexibleTimeWindow.builder().mode(FlexibleTimeWindowMode.OFF).build())
                .target(Target.builder()
                        .arn(targetLambdaArn)
                        .roleArn(schedulerRoleArn)
                        .input(payloadJson)
                        .build());

        if (!daily) {
            request.actionAfterCompletion(ActionAfterCompletion.DELETE);
        }

        client.createSchedule(request.build());
        return scheduleName;
    }

    public void deleteSchedule(String scheduleName) {
        try {
            client.deleteSchedule(DeleteScheduleRequest.builder().name(scheduleName).build());
        } catch (ResourceNotFoundException e) {
            // Already gone - e.g. a one-time alarm that already fired and auto-deleted itself. Fine.
        }
    }

    private String toOneTimeAtExpression(long epochMillis) {
        ZonedDateTime zdt = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.of(timezone));
        return "at(" + zdt.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")) + ")";
    }

    private String toDailyCronExpression(long epochMillis) {
        ZonedDateTime zdt = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.of(timezone));
        // EventBridge Scheduler cron syntax: cron(minute hour day-of-month month day-of-week year)
        return String.format("cron(%d %d * * ? *)", zdt.getMinute(), zdt.getHour());
    }
}
