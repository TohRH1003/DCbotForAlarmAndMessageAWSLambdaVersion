# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

A Discord bot split across AWS Lambda (SAM stack in `template.yaml`) plus one always-on container
(`listener/`, deployed separately via `listener/ecs-template.yaml`). All Java 17, Maven, shaded jars.

## Commands

```bash
# Lambda stack (from repo root; SAM shells out to Maven per function)
sam build
sam deploy                     # samconfig.toml already pins stack/region; --guided for first run

# Build one Lambda directly (faster iteration than a full sam build)
cd lambdas/interactions-handler && mvn clean package

# Listener
cd listener && mvn clean package && java -jar target/discord-listener.jar

# Register slash commands with Discord (needs DISCORD_BOT_TOKEN + DISCORD_APPLICATION_ID)
cd scripts && ./register-commands.sh <guild-id>     # omit guild-id for global (~1h propagation)

# Listener on ECS Fargate — full walkthrough in listener/DEPLOY_ECS.md
aws logs tail /ecs/discord-listener --follow
```

There are no tests and no lint config in this repo.

## Architecture

The central constraint: **Discord only delivers normal chat messages over a persistent Gateway
(WebSocket) connection**, which Lambda structurally cannot hold. Slash commands and scheduled work
*are* HTTP/event-driven, so they run serverless. That split explains every design decision here.

```
Discord slash command --HTTPS--> InteractionsHandlerFunction --> DynamoDB + EventBridge Scheduler
EventBridge Scheduler --invoke--> AlarmFirerFunction        --> Discord REST API
Discord chat message  --Gateway--> listener (always-on)     --HTTPS--> ImageReplyFunction --> S3 + Discord REST
/ask                  --HTTPS--> InteractionsHandlerFunction --async--> AskWorkerFunction --> Bedrock --> Discord REST
```

- **`lambdas/interactions-handler`** — Lambda Function URL with `AuthType: NONE`; authenticated
  instead by Ed25519 signature verification (`DiscordSignatureVerifier`) over the raw body. Must
  answer interaction `type: 1` (PING) with `{"type":1}` or Discord refuses to activate the endpoint.
  Routes `/remind create|list|cancel` and `/ask`.
- **`lambdas/ask-worker`** — invoked asynchronously (`InvocationType=EVENT`) by the interactions
  handler; calls Bedrock and edits the deferred reply. See "Deferred interactions" below.
- **`lambdas/alarm-firer`** — invoked *directly* by EventBridge Scheduler with the schedule's
  Target Input as its payload (`FirerPayload`), no API Gateway or queue in between.
- **`lambdas/image-reply`** — also a Function URL with `AuthType: NONE`, protected in code by an
  `x-listener-secret` header check against `LISTENER_SHARED_SECRET`. Fetches the keyword's image
  from S3 and posts it as `multipart/form-data` to Discord (`MultipartBodyBuilder` is hand-rolled).
- **`listener/`** — the only always-on piece. JDA client whose sole job is matching keywords and
  making one fire-and-forget HTTP call. Deliberately knows nothing about images. Requires
  **Message Content Intent** enabled in the Developer Portal or it dies with `DISALLOWED_INTENTS`.

### Scheduling model (no polling anywhere)

`SchedulerService` creates one EventBridge schedule per reminder:
- one-time → `at(...)` expression + `ActionAfterCompletion: DELETE`, so the schedule cleans itself up
- daily → `cron(m H * * ? *)` with `scheduleExpressionTimezone`, so EventBridge owns the recurrence

DynamoDB is **bookkeeping only** — it exists so `/remind list` and `/remind cancel` work. Nothing
reads it on a timer. `AlarmFirerHandler` deletes the row for one-time alarms; daily alarms keep theirs.
The `GuildIndex` GSI backs `list`. Schedule names are always `alarm-<id>`, matching the IAM policy's
`schedule/default/alarm-*` resource constraint in `template.yaml` — renaming the prefix breaks perms.

### Deferred interactions (`/ask`)

Discord discards any interaction not answered within **3 seconds** — far less than a Bedrock call
takes. So `handleAsk` async-invokes `AskWorkerFunction` and returns interaction **type 5**
(`DEFERRED_CHANNEL_MESSAGE_WITH_SOURCE`); the worker then `PATCH`es
`/webhooks/{application_id}/{interaction_token}/messages/@original` to fill in the answer. Those
webhook URLs authenticate via the interaction token itself, so `ask-worker` deliberately has no
bot token. The token expires **15 minutes** after the command runs.

Any new slow command must follow this same defer-then-edit shape. Every failure path in
`AskWorkerHandler` must still edit the message — otherwise the user is stuck on "Bot is thinking…".

## Gotchas

- **`scripts/commands.json` must contain every command.** Discord's `PUT .../commands` endpoint
  replaces the entire command list, so omitting one deletes it from Discord.
- **Bedrock model access is separate from IAM.** The `bedrock:InvokeModel` policy in
  `template.yaml` does not grant usage — the model must also be enabled once per account/region in
  the Bedrock console. `AskWorkerHandler` catches `AccessDeniedException` and says so in Discord.
- **`deepseek.v3-v1:0` has no cross-region inference profile**, so the model ID takes no `us.`
  prefix and the stack must deploy to a region offering it in-region (`us-east-2` does). The code
  uses the model-agnostic Converse API, so switching models is a `BedrockModelId` param change only.
  DeepSeek-V3.1 is a hybrid reasoning model — `BedrockAskService` filters response content blocks
  to `TEXT`, dropping any `reasoningContent`.
- **Two keyword lists must be kept in sync manually.** `listener/config/keywords.json` (a JSON array —
  the listener only needs to know *whether* to call the Lambda) and
  `lambdas/image-reply/src/main/resources/triggers.json` (keyword → S3 key). Adding a keyword means:
  edit both, upload the image to the `ImagesBucket`, `sam build && sam deploy`, restart the listener.
- **`userIds` is a DynamoDB string set (SS)**, which cannot be empty — `AlarmRepository` writes a
  `"_none_"` placeholder and filters it back out on read. Don't "simplify" that away.
- Secrets (`DiscordBotToken`, `ListenerSharedSecret`) are plain Lambda env vars via CloudFormation
  parameters, not Secrets Manager. `samconfig.toml` has the non-secret params baked in.
- Times are parsed as `yyyy-MM-dd HH:mm` in the stack's `Timezone` parameter (default
  `Asia/Kuala_Lumpur`), never UTC. The same timezone string is passed to EventBridge.
- Each Lambda is an **independent Maven project** with its own `pom.xml` — there is no parent POM,
  so version bumps (AWS SDK, Gson) must be applied in each one.
- `.aws-sam/`, `listener/target/`, and `listener/dependency-reduced-pom.xml` are build output.
