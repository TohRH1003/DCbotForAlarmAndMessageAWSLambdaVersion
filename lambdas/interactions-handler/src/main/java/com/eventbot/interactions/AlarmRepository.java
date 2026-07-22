package com.eventbot.interactions;

import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

import java.util.*;
import java.util.stream.Collectors;

/**
 * DynamoDB is used only for bookkeeping here (so /remind list and /remind cancel work) -
 * the actual firing of a reminder is driven entirely by EventBridge Scheduler, not by
 * anything reading this table on a timer.
 */
public class AlarmRepository {

    private final DynamoDbClient client;
    private final String tableName;

    public AlarmRepository(DynamoDbClient client, String tableName) {
        this.client = client;
        this.tableName = tableName;
    }

    public void save(AlarmRecord alarm) {
        Map<String, AttributeValue> item = new HashMap<>();
        item.put("id", AttributeValue.fromS(alarm.id()));
        item.put("guildId", AttributeValue.fromS(alarm.guildId()));
        item.put("channelId", AttributeValue.fromS(alarm.channelId()));
        item.put("scheduleName", AttributeValue.fromS(alarm.scheduleName()));
        item.put("message", AttributeValue.fromS(alarm.message()));
        // DynamoDB string sets (SS) can't be empty, so use a placeholder when there are no users
        item.put("userIds", AttributeValue.fromSs(alarm.userIds().isEmpty() ? List.of("_none_") : alarm.userIds()));
        item.put("triggerEpochMillis", AttributeValue.fromN(String.valueOf(alarm.triggerEpochMillis())));
        item.put("repeatType", AttributeValue.fromS(alarm.repeatType()));

        client.putItem(PutItemRequest.builder().tableName(tableName).item(item).build());
    }

    public List<AlarmRecord> listByGuild(String guildId) {
        QueryRequest request = QueryRequest.builder()
                .tableName(tableName)
                .indexName("GuildIndex")
                .keyConditionExpression("guildId = :g")
                .expressionAttributeValues(Map.of(":g", AttributeValue.fromS(guildId)))
                .build();

        QueryResponse response = client.query(request);
        return response.items().stream().map(AlarmRepository::fromItem).collect(Collectors.toList());
    }

    public Optional<AlarmRecord> findById(String id) {
        GetItemResponse response = client.getItem(GetItemRequest.builder()
                .tableName(tableName)
                .key(Map.of("id", AttributeValue.fromS(id)))
                .build());
        if (!response.hasItem()) {
            return Optional.empty();
        }
        return Optional.of(fromItem(response.item()));
    }

    public void delete(String id) {
        client.deleteItem(DeleteItemRequest.builder()
                .tableName(tableName)
                .key(Map.of("id", AttributeValue.fromS(id)))
                .build());
    }

    private static AlarmRecord fromItem(Map<String, AttributeValue> item) {
        List<String> userIds = item.containsKey("userIds") ? item.get("userIds").ss() : List.of();
        userIds = userIds.stream().filter(u -> !u.equals("_none_")).collect(Collectors.toList());
        return new AlarmRecord(
                item.get("id").s(),
                item.get("guildId").s(),
                item.get("channelId").s(),
                item.get("scheduleName").s(),
                item.get("message").s(),
                userIds,
                Long.parseLong(item.get("triggerEpochMillis").n()),
                item.get("repeatType").s()
        );
    }
}
