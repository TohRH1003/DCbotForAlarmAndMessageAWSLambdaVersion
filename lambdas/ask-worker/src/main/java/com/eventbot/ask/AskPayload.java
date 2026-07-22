package com.eventbot.ask;

/**
 * Matches the payload built by InteractionsHandler.buildAskPayload(). AWS Lambda's Java runtime
 * deserializes the incoming event into this POJO automatically (via Jackson), so field names
 * here must line up with the JSON keys - hence the getters/setters.
 */
public class AskPayload {

    private String applicationId;
    private String interactionToken;
    private String question;
    private String userId;

    public String getApplicationId() {
        return applicationId;
    }

    public void setApplicationId(String applicationId) {
        this.applicationId = applicationId;
    }

    public String getInteractionToken() {
        return interactionToken;
    }

    public void setInteractionToken(String interactionToken) {
        this.interactionToken = interactionToken;
    }

    public String getQuestion() {
        return question;
    }

    public void setQuestion(String question) {
        this.question = question;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }
}
