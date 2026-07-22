package com.eventbot.ask;

import com.google.gson.JsonObject;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;

/**
 * Completes a deferred interaction. InteractionsHandler already answered Discord with
 * "type 4/5 deferred" (the "Bot is thinking..." state) within the 3-second deadline; this
 * client fills that placeholder in afterwards.
 *
 * These webhook endpoints authenticate via the interaction token in the URL, so no bot token
 * is needed - which is why this Lambda never sees DISCORD_BOT_TOKEN. The token is valid for
 * 15 minutes from when the user ran the command.
 */
public class InteractionFollowupClient {

    /** Discord rejects message content over 2000 chars; leave headroom for the prefix. */
    private static final int MAX_CHUNK = 1900;
    private static final String API_BASE = "https://discord.com/api/v10/webhooks/";

    private final HttpClient httpClient = HttpClient.newHttpClient();

    /**
     * Edits the deferred placeholder with the answer, spilling anything over Discord's
     * message-length limit into additional follow-up messages.
     */
    public void sendAnswer(String applicationId, String interactionToken, String answer) {
        List<String> chunks = splitForDiscord(answer);
        editOriginal(applicationId, interactionToken, chunks.get(0));
        for (int i = 1; i < chunks.size(); i++) {
            createFollowup(applicationId, interactionToken, chunks.get(i));
        }
    }

    public void editOriginal(String applicationId, String interactionToken, String content) {
        send("PATCH", API_BASE + applicationId + "/" + interactionToken + "/messages/@original", content);
    }

    private void createFollowup(String applicationId, String interactionToken, String content) {
        send("POST", API_BASE + applicationId + "/" + interactionToken, content);
    }

    private void send(String method, String url, String content) {
        try {
            JsonObject body = new JsonObject();
            body.addProperty("content", content);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body.toString()))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 300) {
                System.err.println("Discord webhook error " + response.statusCode() + ": " + response.body());
            }
        } catch (Exception e) {
            System.err.println("Failed to deliver interaction follow-up: " + e.getMessage());
        }
    }

    /**
     * Splits on paragraph/line boundaries where possible so code blocks and prose don't get
     * cut mid-word, falling back to a hard cut for a single oversized line.
     */
    static List<String> splitForDiscord(String text) {
        List<String> chunks = new ArrayList<>();
        String remaining = text;
        while (remaining.length() > MAX_CHUNK) {
            int cut = remaining.lastIndexOf('\n', MAX_CHUNK);
            if (cut <= 0) {
                cut = MAX_CHUNK;
            }
            chunks.add(remaining.substring(0, cut));
            remaining = remaining.substring(cut).stripLeading();
        }
        if (!remaining.isEmpty() || chunks.isEmpty()) {
            chunks.add(remaining);
        }
        return chunks;
    }
}
