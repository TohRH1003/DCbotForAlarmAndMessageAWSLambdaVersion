package com.eventbot.firer;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.DeleteItemRequest;

import java.util.Map;
import java.util.stream.Collectors;

/**
 * EventBridge Scheduler invokes this function directly (no queue, no API Gateway) with the
 * exact JSON payload configured as the schedule's "Target > Input" - see SchedulerService in
 * the interactions-handler Lambda for how that schedule gets created.
 */
public class AlarmFirerHandler implements RequestHandler<FirerPayload, Void> {

    private final DiscordRestClient discordClient = new DiscordRestClient(System.getenv("DISCORD_BOT_TOKEN"));
    private final DynamoDbClient dynamoDbClient = DynamoDbClient.create();
    private final String tableName = System.getenv("ALARMS_TABLE_NAME");

    @Override
    public Void handleRequest(FirerPayload payload, Context context) {
        String mentions = (payload.getUserIds() == null || payload.getUserIds().isEmpty())
                ? ""
                : payload.getUserIds().stream().map(id -> "<@" + id + ">").collect(Collectors.joining(" ")) + "\n";

        String content = mentions + ":alarm_clock: **Event Reminder:** " + payload.getMessage();
        discordClient.sendMessage(payload.getChannelId(), content);

        // One-time alarms: the EventBridge schedule already deleted itself
        // (ActionAfterCompletion=DELETE), so just remove the bookkeeping row in DynamoDB.
        // Daily alarms keep their row - the underlying schedule recurs on its own via cron().
        if (!"daily".equals(payload.getRepeatType()) && payload.getId() != null && tableName != null) {
            dynamoDbClient.deleteItem(DeleteItemRequest.builder()
                    .tableName(tableName)
                    .key(Map.of("id", AttributeValue.fromS(payload.getId())))
                    .build());
        }
        return null;
    }
}
