# Deploying the Listener to ECS Fargate

This replaces "run `java -jar discord-listener.jar` on some machine you keep on 24/7" with
a managed container that AWS keeps running for you. **Fargate** is the right AWS service for
this specifically because the listener never receives inbound traffic (it only opens outbound
connections to Discord's Gateway and to your `image-reply` Lambda) - so there's no load
balancer, no public endpoint, no HTTP health check to configure. Just "keep this container running."

## Prerequisites

- Docker Desktop installed and running
- The `template.yaml` Lambda stack already deployed (you need its `ImageReplyFunctionUrl` output)
- AWS CLI configured (same as before)

## 1. Build the Docker image

From the `listener/` folder:

```powershell
cd listener
docker build -t discord-listener .
```

The `Dockerfile` is a **multi-stage build**: the first stage uses a Maven+JDK image to compile
your code, the second stage copies just the finished jar into a small JRE-only image. This
means you don't need Java or Maven installed on whatever machine builds this image - only Docker.

## 2. Create an ECR repository (a private Docker registry) and push your image

```powershell
$region = "us-east-2"                # must match the region the Lambda stack is in
$account = aws sts get-caller-identity --query Account --output text

aws ecr create-repository --repository-name discord-listener --region $region

aws ecr get-login-password --region $region | docker login --username AWS --password-stdin "$account.dkr.ecr.$region.amazonaws.com"

docker tag discord-listener:latest "$account.dkr.ecr.$region.amazonaws.com/discord-listener:latest"
docker push "$account.dkr.ecr.$region.amazonaws.com/discord-listener:latest"
```

## 3. Find a VPC and public subnets to run the task in

Your account's **default VPC** works fine - it already has an Internet Gateway attached, which
the task needs for outbound internet access:

```powershell
aws ec2 describe-vpcs --filters Name=isDefault,Values=true --query "Vpcs[0].VpcId" --output text

aws ec2 describe-subnets --filters Name=vpc-id,Values=<vpc-id-from-above> --query "Subnets[].SubnetId" --output text
```

Grab 2 of the subnet IDs it prints (comma-separate them for the next step).

## 4. Deploy the Fargate service

```powershell
aws cloudformation deploy `
  --template-file ecs-template.yaml `
  --stack-name discord-listener-ecs `
  --capabilities CAPABILITY_IAM `
  --parameter-overrides `
    VpcId=<your-vpc-id> `
    SubnetIds=<subnet-id-1>,<subnet-id-2> `
    ContainerImageUri="$account.dkr.ecr.$region.amazonaws.com/discord-listener:latest" `
    DiscordBotToken=<your-bot-token> `
    ImageReplyFunctionUrl=<ImageReplyFunctionUrl output from template.yaml> `
    ListenerSharedSecret=<the same value you gave 'sam deploy'>
```

This creates: an ECS Cluster, a Task Definition (the container's blueprint), a Service (keeps
exactly 1 copy of that task running, restarting it automatically if it ever crashes), an IAM
role letting ECS pull your image and write logs, and a security group that allows outbound
traffic only.

## 5. Check it's running

```powershell
aws logs tail /ecs/discord-listener --follow
```

You should see the same `Watching for keywords: [...]` and `Listener is running` lines you saw
running it locally. Leave this running for a bit and type a keyword in Discord - you should see
log activity and get the image reply.

## Updating the listener later

Whenever you change the listener's code:

```powershell
docker build -t discord-listener .
docker tag discord-listener:latest "$account.dkr.ecr.$region.amazonaws.com/discord-listener:latest"
docker push "$account.dkr.ecr.$region.amazonaws.com/discord-listener:latest"

aws ecs update-service --cluster discord-listener-cluster --service discord-listener-service --force-new-deployment
```

That last command tells ECS to pull the new image and swap the running task out, without you
needing to redeploy the whole CloudFormation stack.

## Cost note (worth mentioning in your report)

Unlike the Lambda functions, Fargate isn't request-billed - you're paying for the task to exist
24/7. At the smallest size here (0.25 vCPU / 0.5 GB), that's roughly USD $9-13/month depending
on region, since there's no free tier for Fargate itself. If cost matters more than reliability
for a personal project, **Fargate Spot** (add `CapacityProviderStrategy` with `FARGATE_SPOT` in
the Service) cuts that by around 70%, at the cost of AWS occasionally stopping and restarting
your task on short notice - JDA reconnects to Discord automatically when that happens, but
there's a short gap in coverage. Not enabled by default here since predictability seemed more
useful for testing.
