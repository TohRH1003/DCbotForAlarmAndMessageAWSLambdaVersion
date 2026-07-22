package com.eventbot.ask;

import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.*;

import java.time.Duration;

/**
 * Wraps Amazon Bedrock's Converse API. Converse is model-agnostic, so swapping BEDROCK_MODEL_ID
 * for a different Bedrock text model needs no code change here.
 *
 * Note on DeepSeek-V3.1 specifically: it has NO cross-region inference profile, so the model ID
 * is the bare "deepseek.v3-v1:0" - do not prefix it with "us." like Claude/Nova model IDs. That
 * also means this Lambda must run in a region where the model is available in-region (us-east-2
 * is, which is the region samconfig.toml deploys to).
 */
public class BedrockAskService {

    private static final String SYSTEM_PROMPT = """
            You are a helpful assistant answering questions inside a Discord chat.
            Keep answers concise and under 1500 characters unless the user explicitly asks for \
            detail. Use Discord-flavoured markdown for formatting and code blocks.""";

    private final BedrockRuntimeClient client;
    private final String modelId;
    private final int maxTokens;

    public BedrockAskService(String modelId, int maxTokens) {
        this.modelId = modelId;
        this.maxTokens = maxTokens;
        // Non-streaming Converse returns nothing until the whole answer is generated, so the
        // socket sits idle the entire time. The default 30s read timeout would kill long
        // answers, hence the explicit, generous one (still inside this Lambda's own timeout).
        this.client = BedrockRuntimeClient.builder()
                .httpClient(UrlConnectionHttpClient.builder()
                        .socketTimeout(Duration.ofSeconds(110))
                        .build())
                .build();
    }

    public String ask(String question) {
        ConverseResponse response = client.converse(ConverseRequest.builder()
                .modelId(modelId)
                .system(SystemContentBlock.fromText(SYSTEM_PROMPT))
                .messages(Message.builder()
                        .role(ConversationRole.USER)
                        .content(ContentBlock.fromText(question))
                        .build())
                .inferenceConfig(InferenceConfiguration.builder()
                        .maxTokens(maxTokens)
                        .temperature(0.7f)
                        .build())
                .build());

        // DeepSeek-V3.1 is a hybrid reasoning model, so the response can contain
        // reasoningContent blocks alongside the answer. We only want the text ones.
        StringBuilder answer = new StringBuilder();
        for (ContentBlock block : response.output().message().content()) {
            if (block.type() == ContentBlock.Type.TEXT) {
                answer.append(block.text());
            }
        }
        return answer.toString().isBlank()
                ? "(The model returned an empty response.)"
                : answer.toString();
    }
}
