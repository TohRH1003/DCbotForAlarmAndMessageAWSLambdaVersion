package com.eventbot.interactions;

import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.lambda.LambdaClient;
import software.amazon.awssdk.services.lambda.model.InvocationType;
import software.amazon.awssdk.services.lambda.model.InvokeRequest;

import java.nio.charset.StandardCharsets;

/**
 * Hands a /ask question off to AskWorkerFunction with InvocationType=EVENT, i.e. fire-and-forget:
 * the call returns as soon as Lambda has accepted the payload, without waiting for Bedrock. That
 * is the whole point - this handler has to answer Discord inside 3 seconds.
 */
public class AskDispatcher {

    private final LambdaClient client;
    private final String workerFunctionArn;

    public AskDispatcher(LambdaClient client, String workerFunctionArn) {
        this.client = client;
        this.workerFunctionArn = workerFunctionArn;
    }

    public void dispatch(String payloadJson) {
        client.invoke(InvokeRequest.builder()
                .functionName(workerFunctionArn)
                .invocationType(InvocationType.EVENT)
                .payload(SdkBytes.fromString(payloadJson, StandardCharsets.UTF_8))
                .build());
    }
}
