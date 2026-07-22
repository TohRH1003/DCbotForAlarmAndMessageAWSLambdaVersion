package com.eventbot.imagereply;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPEvent;
import com.amazonaws.services.lambda.runtime.events.APIGatewayV2HTTPResponse;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.HashMap;
import java.util.Map;

/**
 * Called by the always-on listener (see /listener) whenever it sees a keyword in a Discord
 * message. This Lambda does the actual work: fetch the right image from S3 and post it back
 * to the channel via Discord's REST API.
 */
public class ImageReplyHandler implements RequestHandler<APIGatewayV2HTTPEvent, APIGatewayV2HTTPResponse> {

    private final S3Client s3Client = S3Client.create();
    private final HttpClient httpClient = HttpClient.newHttpClient();
    private final String bucketName = System.getenv("IMAGES_BUCKET_NAME");
    private final String botToken = System.getenv("DISCORD_BOT_TOKEN");
    private final String sharedSecret = System.getenv("LISTENER_SHARED_SECRET");

    @Override
    public APIGatewayV2HTTPResponse handleRequest(APIGatewayV2HTTPEvent event, Context context) {
        Map<String, String> headers = lowercaseKeys(event.getHeaders());
        if (sharedSecret != null && !sharedSecret.equals(headers.get("x-listener-secret"))) {
            return response(403, "forbidden");
        }

        JsonObject body = JsonParser.parseString(event.getBody()).getAsJsonObject();
        String channelId = body.get("channelId").getAsString();
        String keyword = body.get("keyword").getAsString();

        String s3Key = TriggerMap.getS3KeyForKeyword(keyword);
        if (s3Key == null) {
            return response(404, "no image configured for keyword: " + keyword);
        }

        try {
            ResponseBytes<GetObjectResponse> object = s3Client.getObjectAsBytes(
                    GetObjectRequest.builder().bucket(bucketName).key(s3Key).build());

            String contentType = object.response().contentType() != null
                    ? object.response().contentType() : "application/octet-stream";

            MultipartBodyBuilder multipart = new MultipartBodyBuilder();
            multipart.addFilePart("files[0]", s3Key, object.asByteArray(), contentType);
            byte[] requestBody = multipart.build();

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://discord.com/api/v10/channels/" + channelId + "/messages"))
                    .header("Authorization", "Bot " + botToken)
                    .header("Content-Type", "multipart/form-data; boundary=" + multipart.getBoundary())
                    .POST(HttpRequest.BodyPublishers.ofByteArray(requestBody))
                    .build();

            HttpResponse<String> discordResponse = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (discordResponse.statusCode() >= 300) {
                System.err.println("Discord API error " + discordResponse.statusCode() + ": " + discordResponse.body());
                return response(502, "failed to post image to discord");
            }
            return response(200, "ok");
        } catch (Exception e) {
            System.err.println("Error handling image reply: " + e.getMessage());
            return response(500, "internal error");
        }
    }

    private Map<String, String> lowercaseKeys(Map<String, String> headers) {
        if (headers == null) {
            return Map.of();
        }
        Map<String, String> result = new HashMap<>();
        headers.forEach((k, v) -> result.put(k.toLowerCase(), v));
        return result;
    }

    private APIGatewayV2HTTPResponse response(int status, String message) {
        return APIGatewayV2HTTPResponse.builder()
                .withStatusCode(status)
                .withHeaders(Map.of("Content-Type", "text/plain"))
                .withBody(message)
                .build();
    }
}
