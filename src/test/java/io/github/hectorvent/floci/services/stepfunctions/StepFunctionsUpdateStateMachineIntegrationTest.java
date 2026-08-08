package io.github.hectorvent.floci.services.stepfunctions;

import io.github.hectorvent.floci.testing.RestAssuredJsonUtils;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.is;

/**
 * UpdateStateMachine — the Terraform AWS provider updates an aws_sfn_state_machine in place, so
 * every apply after the initial create failed while Floci returned UnsupportedOperation.
 */
@QuarkusTest
class StepFunctionsUpdateStateMachineIntegrationTest {

    private static final String CT = "application/x-amz-json-1.0";
    private static final String ROLE = "arn:aws:iam::000000000000:role/r";
    private static final String DEF =
            "{\\\"StartAt\\\":\\\"A\\\",\\\"States\\\":{\\\"A\\\":{\\\"Type\\\":\\\"Pass\\\",\\\"End\\\":true}}}";
    private static final String NEW_DEF =
            "{\\\"StartAt\\\":\\\"B\\\",\\\"States\\\":{\\\"B\\\":{\\\"Type\\\":\\\"Pass\\\",\\\"End\\\":true}}}";

    @BeforeAll
    static void setup() {
        RestAssuredJsonUtils.configureAwsContentTypes();
    }

    private static Response call(String target, String body) {
        return given().header("X-Amz-Target", "AWSStepFunctions." + target)
                .contentType(CT).body(body).when().post("/");
    }

    private static String createStateMachine(String prefix) {
        return call("CreateStateMachine",
                "{\"name\":\"" + prefix + System.currentTimeMillis() + "\",\"definition\":\"" + DEF
                        + "\",\"roleArn\":\"" + ROLE + "\"}")
                .then().statusCode(200).extract().jsonPath().getString("stateMachineArn");
    }

    @Test
    void updateReplacesTheDefinitionAndReturnsUpdateDate() {
        String arn = createStateMachine("upd-def-");

        call("UpdateStateMachine", "{\"stateMachineArn\":\"" + arn + "\",\"definition\":\"" + NEW_DEF + "\"}")
                .then().statusCode(200).body("updateDate", greaterThan(0f));

        call("DescribeStateMachine", "{\"stateMachineArn\":\"" + arn + "\"}")
                .then().statusCode(200)
                .body("definition", containsString("\"StartAt\":\"B\""))
                .body("roleArn", is(ROLE));
    }

    @Test
    void updateReplacesOnlyTheRoleArnAndLeavesTheDefinition() {
        String arn = createStateMachine("upd-role-");
        String newRole = "arn:aws:iam::000000000000:role/other";

        call("UpdateStateMachine", "{\"stateMachineArn\":\"" + arn + "\",\"roleArn\":\"" + newRole + "\"}")
                .then().statusCode(200);

        call("DescribeStateMachine", "{\"stateMachineArn\":\"" + arn + "\"}")
                .then().statusCode(200)
                .body("roleArn", is(newRole))
                .body("definition", containsString("\"StartAt\":\"A\""));
    }

    @Test
    void updateWithAnUnchangedDefinitionSucceeds() {
        // The Terraform path that first surfaced this: a no-op re-apply must not fail.
        String arn = createStateMachine("upd-noop-");

        call("UpdateStateMachine", "{\"stateMachineArn\":\"" + arn + "\",\"definition\":\"" + DEF
                + "\",\"roleArn\":\"" + ROLE + "\"}")
                .then().statusCode(200).body("updateDate", greaterThan(0f));
    }

    @Test
    void updatedDefinitionIsUsedBySubsequentExecutions() {
        String arn = createStateMachine("upd-exec-");

        call("UpdateStateMachine", "{\"stateMachineArn\":\"" + arn + "\",\"definition\":\"" + NEW_DEF + "\"}")
                .then().statusCode(200);

        String executionArn = call("StartExecution", "{\"stateMachineArn\":\"" + arn + "\",\"input\":\"{}\"}")
                .then().statusCode(200).extract().jsonPath().getString("executionArn");

        call("GetExecutionHistory", "{\"executionArn\":\"" + executionArn + "\"}")
                .then().statusCode(200)
                .body(containsString("\"B\""));
    }

    @Test
    void updateWithNoUpdatableFieldIsRejected() {
        String arn = createStateMachine("upd-empty-");

        call("UpdateStateMachine", "{\"stateMachineArn\":\"" + arn + "\"}")
                .then().statusCode(400).body(containsString("MissingRequiredParameter"));
    }

    @Test
    void updateAcceptsALoggingConfigurationOnlyRequest() {
        // Floci does not model logging configuration, but AWS counts it as an updatable field —
        // rejecting it would break the Terraform resource when only logging changes.
        String arn = createStateMachine("upd-logging-");

        call("UpdateStateMachine", "{\"stateMachineArn\":\"" + arn
                + "\",\"loggingConfiguration\":{\"level\":\"ALL\",\"includeExecutionData\":true}}")
                .then().statusCode(200).body("updateDate", greaterThan(0f));
    }

    @Test
    void updateWithAnInvalidDefinitionIsRejectedAndLeavesTheStateMachineUnchanged() {
        String arn = createStateMachine("upd-invalid-");

        call("UpdateStateMachine", "{\"stateMachineArn\":\"" + arn + "\",\"definition\":\"not-json\"}")
                .then().statusCode(400);

        call("DescribeStateMachine", "{\"stateMachineArn\":\"" + arn + "\"}")
                .then().statusCode(200)
                .body("definition", containsString("\"StartAt\":\"A\""));
    }

    @Test
    void updateWithPublishReturnsANewVersionArn() {
        String arn = createStateMachine("upd-publish-");

        call("UpdateStateMachine", "{\"stateMachineArn\":\"" + arn + "\",\"definition\":\"" + NEW_DEF
                + "\",\"publish\":true}")
                .then().statusCode(200)
                .body("stateMachineVersionArn", is(arn + ":1"));
    }

    @Test
    void updateOfAMissingStateMachineReturnsStateMachineDoesNotExist() {
        String missing = "arn:aws:states:us-east-1:000000000000:stateMachine:missing-" + System.currentTimeMillis();

        call("UpdateStateMachine", "{\"stateMachineArn\":\"" + missing + "\",\"definition\":\"" + DEF + "\"}")
                .then().statusCode(400).body(containsString("StateMachineDoesNotExist"));
    }
}
