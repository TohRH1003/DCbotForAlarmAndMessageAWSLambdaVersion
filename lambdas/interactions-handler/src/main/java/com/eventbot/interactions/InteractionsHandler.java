package com.eventbot.interactions;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPResponse;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.lambda.LambdaClient;
import software.amazon.awssdk.services.scheduler.SchedulerClient;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;

/**
 * This function is invoked directly by Discord via its "Interactions Endpoint URL" - a Lambda
 * Function URL configured in template.yaml. There is no Gateway/WebSocket connection involved
 * for slash commands; Discord POSTs each interaction as plain HTTPS, which is exactly what
 * makes this part serverless-friendly (unlike the keyword-image feature - see /listener).
 */
public class InteractionsHandler implements RequestHandler<APIGatewayV2HTTPEvent, APIGatewayV2HTTPResponse> {

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final List<String> USER_OPTION_NAMES = List.of("user1", "user2", "user3", "user4", "user5");

    private final String publicKey = System.getenv("DISCORD_PUBLIC_KEY");
    private final String timezone = System.getenv().getOrDefault("TIMEZONE", "Asia/Kuala_Lumpur");
    private final ZoneId zoneId = ZoneId.of(timezone);

    private final AlarmRepository alarmRepository = new AlarmRepository(
            DynamoDbClient.create(), System.getenv("ALARMS_TABLE_NAME"));
    private final SchedulerService schedulerService = new SchedulerService(
            SchedulerClient.create(),
            System.getenv("ALARM_FIRER_FUNCTION_ARN"),
            System.getenv("SCHEDULER_ROLE_ARN"),
            timezone);
    private final AskDispatcher askDispatcher = new AskDispatcher(
            LambdaClient.create(), System.getenv("ASK_WORKER_FUNCTION_ARN"));

    @Override
    public APIGatewayV2HTTPResponse handleRequest(APIGatewayV2HTTPEvent event, Context context) {
        String body = event.getBody();
        Map<String, String> headers = lowercaseKeys(event.getHeaders());
        String signature = headers.get("x-signature-ed25519");
        String timestamp = headers.get("x-signature-timestamp");

        if (!DiscordSignatureVerifier.isValid(publicKey, signature, timestamp, body)) {
            return jsonResponse(401, "{\"error\":\"invalid request signature\"}");
        }

        JsonObject interaction = JsonParser.parseString(body).getAsJsonObject();
        int type = interaction.get("type").getAsInt();

        if (type == 1) {
            // PING - Discord sends this once when you first save the Interactions Endpoint URL,
            // and must get exactly this response back or it will refuse to activate the endpoint.
            return jsonResponse(200, "{\"type\":1}");
        }

        if (type == 2) {
            return handleCommand(interaction);
        }

        return jsonResponse(400, "{\"error\":\"unsupported interaction type\"}");
    }

    private APIGatewayV2HTTPResponse handleCommand(JsonObject interaction) {
        JsonObject data = interaction.getAsJsonObject("data");
        String commandName = data.get("name").getAsString();
        return switch (commandName) {
            case "remind" -> handleRemind(interaction, data);
            case "ask" -> handleAsk(interaction, data);
            default -> replyMessage("Unknown command.", true);
        };
    }

    private APIGatewayV2HTTPResponse handleRemind(JsonObject interaction, JsonObject data) {
        JsonObject subcommandOption = data.getAsJsonArray("options").get(0).getAsJsonObject();
        String subcommand = subcommandOption.get("name").getAsString();
        Map<String, JsonElement> options = readOptions(subcommandOption);

        String guildId = interaction.has("guild_id") ? interaction.get("guild_id").getAsString() : null;
        if (guildId == null) {
            return replyMessage("This command can only be used inside a server.", true);
        }
        String channelId = interaction.get("channel_id").getAsString();

        return switch (subcommand) {
            case "create" -> handleCreate(options, guildId, channelId);
            case "list" -> handleList(guildId);
            case "cancel" -> handleCancel(options);
            default -> replyMessage("Unknown subcommand.", true);
        };
    }

    private APIGatewayV2HTTPResponse handleCreate(Map<String, JsonElement> options, String guildId, String channelId) {
        String timeStr = options.get("time").getAsString();
        String message = options.get("message").getAsString();
        String repeat = options.containsKey("repeat") ? options.get("repeat").getAsString() : "none";

        long triggerMillis;
        try {
            LocalDateTime localDateTime = LocalDateTime.parse(timeStr, TIME_FORMAT);
            ZonedDateTime zoned = localDateTime.atZone(zoneId);
            triggerMillis = zoned.toInstant().toEpochMilli();
        } catch (DateTimeParseException e) {
            return replyMessage("Invalid time format. Please use `yyyy-MM-dd HH:mm`, e.g. `2026-07-15 18:00` ("
                    + timezone + ").", true);
        }

        if (triggerMillis <= System.currentTimeMillis()) {
            return replyMessage("That time is in the past. Please choose a future date/time.", true);
        }

        List<String> userIds = new ArrayList<>();
        for (String optionName : USER_OPTION_NAMES) {
            if (options.containsKey(optionName)) {
                userIds.add(options.get(optionName).getAsString());
            }
        }

        String id = UUID.randomUUID().toString().substring(0, 8);
        boolean daily = "daily".equals(repeat);

        String payloadJson = buildFirerPayload(id, channelId, message, userIds, repeat);
        String scheduleName = schedulerService.createSchedule(id, triggerMillis, daily, payloadJson);

        AlarmRecord record = new AlarmRecord(id, guildId, channelId, scheduleName, message, userIds, triggerMillis, repeat);
        alarmRepository.save(record);

        String repeatNote = daily ? " (repeats daily)" : "";
        return replyMessage("Reminder `" + id + "` set for **" + timeStr + "** (" + timezone + ")" + repeatNote
                + ". " + userIds.size() + " user(s) will be tagged when it fires.", true);
    }

    private APIGatewayV2HTTPResponse handleList(String guildId) {
        List<AlarmRecord> alarms = alarmRepository.listByGuild(guildId);
        if (alarms.isEmpty()) {
            return replyMessage("There are no upcoming reminders in this server.", true);
        }
        alarms.sort(Comparator.comparingLong(AlarmRecord::triggerEpochMillis));

        StringBuilder sb = new StringBuilder("**Upcoming reminders:**\n");
        for (AlarmRecord alarm : alarms) {
            ZonedDateTime zdt = java.time.Instant.ofEpochMilli(alarm.triggerEpochMillis()).atZone(zoneId);
            String repeatTag = "daily".equals(alarm.repeatType()) ? " (daily)" : "";
            sb.append("`").append(alarm.id()).append("` - ")
                    .append(zdt.format(TIME_FORMAT)).append(repeatTag).append(" - ")
                    .append(alarm.message()).append("\n");
        }
        return replyMessage(sb.toString(), true);
    }

    private APIGatewayV2HTTPResponse handleCancel(Map<String, JsonElement> options) {
        String id = options.get("id").getAsString();
        Optional<AlarmRecord> record = alarmRepository.findById(id);
        if (record.isEmpty()) {
            return replyMessage("Could not find a reminder with ID `" + id + "`.", true);
        }
        schedulerService.deleteSchedule(record.get().scheduleName());
        alarmRepository.delete(id);
        return replyMessage("Reminder `" + id + "` has been cancelled.", true);
    }

    /**
     * Bedrock takes far longer than Discord's hard 3-second interaction deadline, so we can't
     * answer inline. Instead: hand the question to AskWorkerFunction asynchronously and reply
     * "deferred" straight away - Discord shows "Bot is thinking..." and the worker edits that
     * placeholder with the real answer when Bedrock comes back.
     */
    private APIGatewayV2HTTPResponse handleAsk(JsonObject interaction, JsonObject data) {
        Map<String, JsonElement> options = readOptions(data);
        String question = options.containsKey("question") ? options.get("question").getAsString() : "";
        if (question.isBlank()) {
            return replyMessage("Please include a question.", true);
        }

        try {
            askDispatcher.dispatch(buildAskPayload(
                    interaction.get("application_id").getAsString(),
                    interaction.get("token").getAsString(),
                    question,
                    resolveUserId(interaction)));
        } catch (Exception e) {
            System.err.println("Failed to dispatch /ask to the worker: " + e);
            return replyMessage("Couldn't reach the AI service right now. Please try again.", true);
        }

        return deferredResponse();
    }

    /** guild interactions carry the caller under "member", DMs under "user". */
    private String resolveUserId(JsonObject interaction) {
        JsonObject user = interaction.has("member")
                ? interaction.getAsJsonObject("member").getAsJsonObject("user")
                : interaction.getAsJsonObject("user");
        return user == null ? null : user.get("id").getAsString();
    }

    private Map<String, JsonElement> readOptions(JsonObject owner) {
        Map<String, JsonElement> options = new HashMap<>();
        if (owner.has("options")) {
            for (JsonElement el : owner.getAsJsonArray("options")) {
                JsonObject opt = el.getAsJsonObject();
                options.put(opt.get("name").getAsString(), opt.get("value"));
            }
        }
        return options;
    }

    private String buildAskPayload(String applicationId, String interactionToken,
                                    String question, String userId) {
        JsonObject obj = new JsonObject();
        obj.addProperty("applicationId", applicationId);
        obj.addProperty("interactionToken", interactionToken);
        obj.addProperty("question", question);
        obj.addProperty("userId", userId);
        return obj.toString();
    }

    private String buildFirerPayload(String id, String channelId, String message,
                                      List<String> userIds, String repeatType) {
        JsonObject obj = new JsonObject();
        obj.addProperty("id", id);
        obj.addProperty("channelId", channelId);
        obj.addProperty("message", message);
        obj.addProperty("repeatType", repeatType);
        JsonArray users = new JsonArray();
        userIds.forEach(users::add);
        obj.add("userIds", users);
        return obj.toString();
    }

    private APIGatewayV2HTTPResponse replyMessage(String content, boolean ephemeral) {
        JsonObject data = new JsonObject();
        data.addProperty("content", content);
        if (ephemeral) {
            data.addProperty("flags", 64); // EPHEMERAL - only the command user sees this
        }
        JsonObject response = new JsonObject();
        response.addProperty("type", 4); // CHANNEL_MESSAGE_WITH_SOURCE
        response.add("data", data);
        return jsonResponse(200, response.toString());
    }

    private APIGatewayV2HTTPResponse deferredResponse() {
        JsonObject response = new JsonObject();
        response.addProperty("type", 5); // DEFERRED_CHANNEL_MESSAGE_WITH_SOURCE
        response.add("data", new JsonObject()); // no flags = the answer is public in the channel
        return jsonResponse(200, response.toString());
    }

    private APIGatewayV2HTTPResponse jsonResponse(int status, String body) {
        return APIGatewayV2HTTPResponse.builder()
                .withStatusCode(status)
                .withHeaders(Map.of("Content-Type", "application/json"))
                .withBody(body)
                .build();
    }

    private Map<String, String> lowercaseKeys(Map<String, String> headers) {
        if (headers == null) {
            return Map.of();
        }
        Map<String, String> result = new HashMap<>();
        headers.forEach((k, v) -> result.put(k.toLowerCase(), v));
        return result;
    }
}
