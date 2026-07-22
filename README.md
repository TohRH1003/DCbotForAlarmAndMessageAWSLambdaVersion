# Discord Event Bot - AWS Serverless Edition

This is the AWS Lambda version of the bot. Read this before deploying - the architecture is
meaningfully different from a normal always-on Discord bot, for reasons explained below.

## Why this isn't "the same bot on Lambda"

Discord only pushes normal chat messages over a persistent Gateway (WebSocket) connection.
There is no webhook or HTTP callback Discord can send you for "a message was posted" - so
Lambda, which only runs in response to an event (HTTP request, schedule, queue message, etc.),
structurally cannot see regular chat messages by itself.

Slash commands are different: Discord supports an **Interactions Endpoint URL** that it calls
over plain HTTPS, which fits Lambda perfectly. Scheduled reminders are also a great fit, since
Amazon EventBridge Scheduler can invoke a Lambda at an exact time.

So the architecture here is:

```
Discord slash command  ---HTTPS--->  InteractionsHandlerFunction  ---> DynamoDB + EventBridge Scheduler
EventBridge Scheduler  ---invoke--->  AlarmFirerFunction  ---> Discord REST API (sends the reminder)
Discord chat message  ---Gateway--->  listener (always-on)  ---HTTPS--->  ImageReplyFunction ---> S3 + Discord REST API
/ask  --->  InteractionsHandlerFunction (replies "thinking...")  ---async--->  AskWorkerFunction ---> Bedrock ---> Discord REST API
```

The **listener** is a small always-on Java process whose only job is watching for keywords and
making one HTTP call when it sees one. Everything else - the image lookup, the actual Discord
reply, all `/remind` logic, all alarm firing - runs in Lambda.

## What you need before starting

- An AWS account, with the [AWS CLI](https://docs.aws.amazon.com/cli/latest/userguide/getting-started-install.html) and [AWS SAM CLI](https://docs.aws.amazon.com/serverless-application-model/latest/developerguide/install-sam-cli.html) installed and configured (`aws configure`)
- Java 17+ and Maven (SAM shells out to Maven to build the Java Lambdas)
- Your Discord bot's **token**, **public key**, and **application ID** (all on the Discord Developer Portal - Bot tab and General Information tab)
- Somewhere to run the listener 24/7 - a free-tier EC2 t3.micro/t4g.micro, a small VPS, a Fly.io/Railway container, or even a Raspberry Pi all work fine, since it does almost nothing

## 1. Deploy the AWS stack

From this folder:

```bash
sam build
sam deploy --guided
```

`sam deploy --guided` will ask for:
- Stack name (e.g. `discord-event-bot`)
- AWS Region
- `DiscordBotToken`, `DiscordPublicKey` - from the Developer Portal
- `Timezone` - defaults to `Asia/Kuala_Lumpur`
- `ListenerSharedSecret` - make up any long random string; this is just so random people on the internet can't spam your `ImageReplyFunction` Function URL

After it finishes, note the three values in the **Outputs** section:
- `InteractionsEndpointUrl`
- `ImageReplyFunctionUrl`
- `ImagesBucketName`

## 2. Point Discord at your Interactions Endpoint

Discord Developer Portal -> your app -> **General Information** -> **Interactions Endpoint URL** ->
paste in `InteractionsEndpointUrl` -> Save.

Discord immediately sends a test `PING` to verify the endpoint responds correctly - if
`InteractionsHandlerFunction` is deployed and its signature check passes, this succeeds instantly.
If it fails, double-check `DiscordPublicKey` was set correctly in step 1.

## 3. Register the slash commands

```bash
cd scripts
export DISCORD_BOT_TOKEN="your-token"
export DISCORD_APPLICATION_ID="your-application-id"
./register-commands.sh <your-test-guild-id>   # instant, good for development
# or: ./register-commands.sh                  # global, can take up to ~1 hour
```

This registers everything in `scripts/commands.json` (`/remind` and `/ask`). Discord's endpoint
**replaces** your whole command list, so always keep every command in that one file.

## 3b. Enable Bedrock model access for /ask

The IAM policy in `template.yaml` is not enough on its own - Bedrock foundation models must also
be enabled once per account, per region:

**Bedrock console -> Model access -> Modify model access -> enable DeepSeek-V3.1 -> Save.**

Until you do this, `/ask` replies with a "this account doesn't have access to the Bedrock model
yet" warning. To confirm the model is available in your region:

```bash
aws bedrock list-foundation-models --region us-east-2 --query "modelSummaries[?contains(modelId,'deepseek')].modelId"
```

DeepSeek-V3.1 (`deepseek.v3-v1:0`) has **no cross-region inference profile**, so it only works in
regions where it is offered in-region - `us-east-2` (which `samconfig.toml` deploys to), plus
`us-east-1`, `us-west-2`, `eu-west-2`, `eu-north-1`, `ap-southeast-3` and several others. To use a
different model instead, override the `BedrockModelId` parameter - the code calls Bedrock's
model-agnostic Converse API, so no code change is needed.

## 4. Upload your keyword-triggered images

```bash
aws s3 cp path/to/hello.png   s3://<ImagesBucketName>/hello.png
aws s3 cp path/to/congrats.png s3://<ImagesBucketName>/congrats.png
aws s3 cp path/to/gg.png      s3://<ImagesBucketName>/gg.png
```

To add a new keyword: add it to `lambdas/image-reply/src/main/resources/triggers.json`
(keyword -> S3 key), upload the matching image to S3, add the same keyword to
`listener/config/keywords.json`, redeploy the stack (`sam build && sam deploy`), and restart
the listener. These two keyword lists are intentionally separate (the listener only needs to
know *whether* to call the Lambda, not which image) - just keep them in sync manually.

## 5. Run the listener

```bash
cd listener
mvn clean package

export DISCORD_BOT_TOKEN="your-token"
export IMAGE_REPLY_FUNCTION_URL="<ImageReplyFunctionUrl from step 1>"
export LISTENER_SHARED_SECRET="<the same value you gave sam deploy>"

java -jar target/discord-listener.jar
```

Same as before: **Message Content Intent** must be enabled in the Developer Portal (Bot ->
Privileged Gateway Intents), or the listener will crash with a `DISALLOWED_INTENTS` error.

## Trying it out

- `/remind create time:2026-07-15 18:00 message:Basketball match! user1:@Friend repeat:Every day`
- `/remind list`, `/remind cancel id:<id>`
- `/ask question:Explain the difference between Fargate and Lambda in two sentences`
- Type a message containing `hello`, `congrats`, or `gg` in a channel the listener can see

## Project structure

```
template.yaml                          # SAM template: 4 Lambdas, DynamoDB, S3, IAM roles
lambdas/
├── interactions-handler/              # Handles /remind create|list|cancel and /ask (Function URL)
├── alarm-firer/                       # Invoked by EventBridge Scheduler at the reminder's time
├── image-reply/                       # Invoked by the listener; fetches from S3, posts to Discord
└── ask-worker/                        # Invoked async for /ask; calls Bedrock, edits the reply
listener/                              # The only always-on piece - watches for keywords
scripts/
├── commands.json                      # /remind and /ask command definitions
└── register-commands.sh               # One-time (or per-change) registration script
```

## Cost and design notes for your report

- **DynamoDB** here is pure bookkeeping for `/remind list` / `/remind cancel` - the actual
  firing is driven entirely by EventBridge Scheduler's `cron()`/`at()` expressions, not by
  anything polling the table. This avoids the "check every 30 seconds" loop the original
  always-on version needed.
- **One-time reminders** use `ActionAfterCompletion: DELETE` on their EventBridge schedule, so
  they clean themselves up after firing once - no separate cleanup job needed.
- **Daily reminders** are a recurring `cron()` schedule evaluated in your chosen timezone -
  EventBridge handles the recurrence natively, so there's no "add 24 hours and re-save" logic
  anywhere in this version (unlike the always-on version).
- **`/ask` needs two Lambdas, not one.** Discord discards any interaction that isn't answered
  within **3 seconds**, and a Bedrock call takes far longer. So `InteractionsHandlerFunction`
  answers with a *deferred* response (interaction type 5 - the "Bot is thinking..." state),
  asynchronously invokes `AskWorkerFunction`, and returns immediately. The worker then edits that
  placeholder message through the interaction webhook, which stays valid for 15 minutes. This is
  the standard pattern for any slow slash command, and it's also why the worker never needs the
  bot token - the interaction token in the callback URL is its own authentication.
- **Cold starts**: Java Lambdas are noticeably slower to cold-start than Node.js or Python
  ones (often 1-3s vs a few hundred ms). For a personal Discord bot this is rarely noticeable
  since `/remind` responses just need to land inside Discord's 3-second interaction window,
  but it's worth knowing and mentioning if your report compares runtime choices.
- **Security**: the bot token and Discord public key are passed as plain Lambda environment
  variables here for simplicity. For a production system, AWS Secrets Manager (with the Lambda
  fetching the secret at cold start) is the more hardened approach - worth mentioning as a
  possible improvement.
- This project could not be built or deployed inside the sandbox that generated it (no network
  access to AWS or Maven Central from that environment), so **please run `sam build` yourself
  and send me the exact error if anything doesn't compile or deploy** - happy to debug quickly.
"# DCbotForAlarmAndMessageAWSLambdaVersion" 
