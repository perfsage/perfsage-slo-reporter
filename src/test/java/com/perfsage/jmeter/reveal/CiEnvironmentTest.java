package com.perfsage.jmeter.reveal;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class CiEnvironmentTest {

    @Test
    void githubActionsPullRequest() {
        CiEnvironment ci = CiEnvironment.detect(Map.of(
                "GITHUB_ACTIONS", "true",
                "GITHUB_RUN_ID", "1234567890",
                "GITHUB_RUN_NUMBER", "1872",
                "GITHUB_SERVER_URL", "https://github.com",
                "GITHUB_REPOSITORY", "example/checkout",
                "GITHUB_REF", "refs/pull/412/merge",
                "GITHUB_HEAD_REF", "feature/x",
                "GITHUB_REF_NAME", "412/merge",
                "GITHUB_SHA", "9f1c2d3e"));
        assertEquals("github", ci.provider());
        assertEquals("1234567890", ci.pipelineId());
        assertEquals("https://github.com/example/checkout/actions/runs/1234567890", ci.url());
        assertEquals("feature/x", ci.branch());
        assertEquals("412", ci.pr());
        assertEquals("9f1c2d3e", ci.gitSha());
        assertEquals("1872", ci.build());
    }

    @Test
    void gitlabJenkinsAzureCircleAndBuildkite() {
        CiEnvironment gl = CiEnvironment.detect(Map.of("GITLAB_CI", "true", "CI_PIPELINE_ID", "77",
                "CI_PIPELINE_URL", "https://gitlab.example.com/p/-/pipelines/77", "CI_COMMIT_REF_NAME", "main",
                "CI_MERGE_REQUEST_IID", "9", "CI_COMMIT_SHA", "abc", "CI_PIPELINE_IID", "12"));
        assertEquals("gitlab", gl.provider());
        assertEquals("9", gl.pr());
        assertEquals("12", gl.build());

        CiEnvironment jk = CiEnvironment.detect(Map.of("JENKINS_URL", "https://ci/", "BUILD_NUMBER", "5",
                "BUILD_URL", "https://ci/job/x/5/", "BRANCH_NAME", "release/1.4", "CHANGE_ID", "33", "GIT_COMMIT", "def",
                "JOB_NAME", "x"));
        assertEquals("jenkins", jk.provider());
        assertEquals("x#5", jk.pipelineId());
        assertEquals("release/1.4", jk.branch());
        assertEquals("33", jk.pr());
        assertEquals("def", jk.gitSha());

        CiEnvironment az = CiEnvironment.detect(Map.of("TF_BUILD", "True", "BUILD_BUILDID", "88",
                "SYSTEM_COLLECTIONURI", "https://dev.azure.com/org/", "SYSTEM_TEAMPROJECT", "proj",
                "BUILD_SOURCEBRANCHNAME", "main", "BUILD_SOURCEVERSION", "fed", "BUILD_BUILDNUMBER", "20261222.1"));
        assertEquals("azure", az.provider());
        assertEquals("https://dev.azure.com/org/proj/_build/results?buildId=88", az.url());

        CiEnvironment cc = CiEnvironment.detect(Map.of("CIRCLECI", "true", "CIRCLE_WORKFLOW_ID", "wf",
                "CIRCLE_BUILD_URL", "https://circleci.com/x", "CIRCLE_BRANCH", "b", "CIRCLE_SHA1", "s", "CIRCLE_BUILD_NUM", "3"));
        assertEquals("circleci", cc.provider());

        CiEnvironment bk = CiEnvironment.detect(Map.of("BUILDKITE", "true", "BUILDKITE_BUILD_ID", "id",
                "BUILDKITE_BUILD_URL", "https://buildkite.com/x", "BUILDKITE_BRANCH", "b",
                "BUILDKITE_PULL_REQUEST", "false", "BUILDKITE_COMMIT", "c", "BUILDKITE_BUILD_NUMBER", "4"));
        assertEquals("buildkite", bk.provider());
        assertNull(bk.pr(), "BUILDKITE_PULL_REQUEST=false means no PR");
    }

    @Test
    void noCiMeansNull() {
        assertNull(CiEnvironment.detect(Map.of("HOME", "/root")));
    }
}
