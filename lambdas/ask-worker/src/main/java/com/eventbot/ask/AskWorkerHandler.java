package com.eventbot.ask;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import software.amazon.awssdk.services.bedrockruntime.model.AccessDeniedException;
import software.amazon.awssdk.services.bedrockruntime.model.ThrottlingException;
import software.amazon.awssdk.services.bedrockruntime.model.ValidationException;

/**
 * Invoked asynchronously (InvocationType=EVENT) by InteractionsHandler for /ask.
 *
 * Why this is a separate function at all: Discord kills any interaction that isn't answered
 * within 3 seconds, and a Bedrock call takes far longer than that. So InteractionsHandler
 * immediately answers "deferred" (the "Bot is thinking..." state) and hands the real work here,
 * where we have up to 15 minutes - the lifetime of the interaction token - to reply.
 */
public class AskWorkerHandler implements RequestHandler<AskPayload, Void> {

    private final BedrockAskService bedrock = new BedrockAskService(
            System.getenv("BEDROCK_MODEL_ID"),
            Integer.parseInt(System.getenv().getOrDefault("BEDROCK_MAX_TOKENS", "2000")));
    private final InteractionFollowupClient discord = new InteractionFollowupClient();

    @Override
    public Void handleRequest(AskPayload payload, Context context) {
        String appId = payload.getApplicationId();
        String token = payload.getInteractionToken();

        try {
            String answer = bedrock.ask(payload.getQuestion());
            discord.sendAnswer(appId, token, answer);
        } catch (AccessDeniedException e) {
            // Bedrock model access is granted per-account, per-region and is NOT implied by the
            // IAM policy in template.yaml - it has to be requested once in the Bedrock console.
            System.err.println("Bedrock access denied: " + e.getMessage());
            discord.editOriginal(appId, token, ":warning: This account doesn't have access to the "
                    + "Bedrock model yet. Enable it under Bedrock console -> Model access.");
        } catch (ThrottlingException e) {
            System.err.println("Bedrock throttled: " + e.getMessage());
            discord.editOriginal(appId, token, ":hourglass: The model is rate-limited right now. "
                    + "Please try again in a moment.");
        } catch (ValidationException e) {
            System.err.println("Bedrock rejected the request: " + e.getMessage());
            discord.editOriginal(appId, token, ":warning: The model rejected that request: "
                    + e.awsErrorDetails().errorMessage());
        } catch (Exception e) {
            // Anything else still needs *some* reply, or the user is stuck looking at
            // "Bot is thinking..." until Discord times the interaction out.
            System.err.println("Unexpected error answering /ask: " + e);
            discord.editOriginal(appId, token, ":warning: Something went wrong while asking the model.");
        }
        return null;
    }
}
