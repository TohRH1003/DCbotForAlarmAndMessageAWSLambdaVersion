package com.eventbot.listener;

import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.regex.Pattern;

/**
 * This is the ONLY job this whole always-on process has. Everything else (image lookup,
 * sending the reply, /remind commands, alarm firing) lives in AWS Lambda - this class just
 * watches the Discord Gateway (which Lambda structurally cannot do) and makes one HTTP call
 * when a keyword shows up.
 */
public class KeywordWatcher extends ListenerAdapter {

    private final List<String> keywords;
    private final String imageReplyFunctionUrl;
    private final String sharedSecret;
    private final HttpClient httpClient = HttpClient.newHttpClient();

    public KeywordWatcher(List<String> keywords, String imageReplyFunctionUrl, String sharedSecret) {
        this.keywords = keywords;
        this.imageReplyFunctionUrl = imageReplyFunctionUrl;
        this.sharedSecret = sharedSecret;
    }

    @Override
    public void onMessageReceived(MessageReceivedEvent event) {
        if (event.getAuthor().isBot()) {
            return;
        }
        String content = event.getMessage().getContentRaw().toLowerCase();
        for (String keyword : keywords) {
            if (containsWord(content, keyword)) {
                notifyLambda(event.getChannel().getId(), keyword);
                return;
            }
        }
    }

    private boolean containsWord(String content, String keyword) {
        return Pattern.compile("\\b" + Pattern.quote(keyword.toLowerCase()) + "\\b").matcher(content).find();
    }

    private void notifyLambda(String channelId, String keyword) {
        try {
            String body = String.format("{\"channelId\":\"%s\",\"keyword\":\"%s\"}", channelId, keyword);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(imageReplyFunctionUrl))
                    .header("Content-Type", "application/json")
                    .header("x-listener-secret", sharedSecret)
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            // Fire-and-forget: we don't need the Lambda's response before continuing to watch
            // for the next message, and we don't want a slow Lambda cold start to block us.
            httpClient.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                    .exceptionally(ex -> {
                        System.err.println("Failed to notify image-reply Lambda: " + ex.getMessage());
                        return null;
                    });
        } catch (Exception e) {
            System.err.println("Error building request to Lambda: " + e.getMessage());
        }
    }
}
