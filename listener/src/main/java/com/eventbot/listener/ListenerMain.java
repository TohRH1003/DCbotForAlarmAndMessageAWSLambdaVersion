package com.eventbot.listener;

import com.google.gson.Gson;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.requests.GatewayIntent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class ListenerMain {

    public static void main(String[] args) throws Exception {
        String token = requireEnv("DISCORD_BOT_TOKEN");
        String functionUrl = requireEnv("IMAGE_REPLY_FUNCTION_URL");
        String sharedSecret = requireEnv("LISTENER_SHARED_SECRET");
        String keywordsPath = System.getenv().getOrDefault("KEYWORDS_FILE_PATH", "config/keywords.json");

        List<String> keywords = loadKeywords(keywordsPath);
        System.out.println("Watching for keywords: " + keywords);

        JDABuilder.createDefault(token)
                // MESSAGE_CONTENT must also be enabled in the Discord Developer Portal
                // (Bot -> Privileged Gateway Intents), same as the original single-process bot.
                .enableIntents(GatewayIntent.MESSAGE_CONTENT, GatewayIntent.GUILD_MESSAGES)
                .addEventListeners(new KeywordWatcher(keywords, functionUrl, sharedSecret))
                .build()
                .awaitReady();

        System.out.println("Listener is running - watching for keywords, delegating everything else to Lambda.");
    }

    @SuppressWarnings("unchecked")
    private static List<String> loadKeywords(String path) throws Exception {
        String json = Files.readString(Path.of(path));
        return new Gson().fromJson(json, List.class);
    }

    private static String requireEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Environment variable " + name + " is not set.");
        }
        return value;
    }
}
