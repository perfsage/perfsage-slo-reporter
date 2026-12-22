package com.perfsage.jmeter.reveal;

import java.util.Map;

/**
 * CI metadata read from well-known environment variables (GitHub Actions, GitLab CI, Jenkins,
 * Azure Pipelines, CircleCI, Buildkite). Any field may be null.
 */
public record CiEnvironment(String provider, String pipelineId, String url, String branch, String pr,
                            String gitSha, String build) {

    /** CI metadata from {@code env}, or null when no supported CI is detected. */
    public static CiEnvironment detect(Map<String, String> env) {
        if ("true".equalsIgnoreCase(env.get("GITHUB_ACTIONS"))) {
            String runId = env.get("GITHUB_RUN_ID");
            String url = env.get("GITHUB_SERVER_URL") != null && env.get("GITHUB_REPOSITORY") != null && runId != null
                    ? env.get("GITHUB_SERVER_URL") + "/" + env.get("GITHUB_REPOSITORY") + "/actions/runs/" + runId : null;
            String ref = env.get("GITHUB_REF");
            String pr = null;
            if (ref != null && ref.startsWith("refs/pull/")) {
                String rest = ref.substring("refs/pull/".length());
                int slash = rest.indexOf('/');
                pr = slash > 0 ? rest.substring(0, slash) : rest;
            }
            return new CiEnvironment("github", runId, url,
                    firstNonBlank(env.get("GITHUB_HEAD_REF"), env.get("GITHUB_REF_NAME")), pr,
                    env.get("GITHUB_SHA"), env.get("GITHUB_RUN_NUMBER"));
        }
        if (env.containsKey("GITLAB_CI")) {
            return new CiEnvironment("gitlab", env.get("CI_PIPELINE_ID"), env.get("CI_PIPELINE_URL"),
                    firstNonBlank(env.get("CI_MERGE_REQUEST_SOURCE_BRANCH_NAME"), env.get("CI_COMMIT_REF_NAME")),
                    env.get("CI_MERGE_REQUEST_IID"), env.get("CI_COMMIT_SHA"), env.get("CI_PIPELINE_IID"));
        }
        if (env.containsKey("JENKINS_URL")) {
            String job = env.get("JOB_NAME");
            String num = env.get("BUILD_NUMBER");
            String pipeline = job != null && num != null ? job + "#" + num : num;
            return new CiEnvironment("jenkins", pipeline, env.get("BUILD_URL"),
                    firstNonBlank(env.get("BRANCH_NAME"), env.get("GIT_BRANCH")), env.get("CHANGE_ID"),
                    env.get("GIT_COMMIT"), num);
        }
        if ("true".equalsIgnoreCase(env.get("TF_BUILD"))) {
            String id = env.get("BUILD_BUILDID");
            String collection = env.get("SYSTEM_COLLECTIONURI");
            String project = env.get("SYSTEM_TEAMPROJECT");
            String url = collection != null && project != null && id != null
                    ? (collection.endsWith("/") ? collection : collection + "/") + project + "/_build/results?buildId=" + id
                    : null;
            return new CiEnvironment("azure", id, url, env.get("BUILD_SOURCEBRANCHNAME"),
                    env.get("SYSTEM_PULLREQUEST_PULLREQUESTNUMBER"), env.get("BUILD_SOURCEVERSION"),
                    env.get("BUILD_BUILDNUMBER"));
        }
        if ("true".equalsIgnoreCase(env.get("CIRCLECI"))) {
            return new CiEnvironment("circleci", env.get("CIRCLE_WORKFLOW_ID"), env.get("CIRCLE_BUILD_URL"),
                    env.get("CIRCLE_BRANCH"), env.get("CIRCLE_PR_NUMBER"), env.get("CIRCLE_SHA1"),
                    env.get("CIRCLE_BUILD_NUM"));
        }
        if ("true".equalsIgnoreCase(env.get("BUILDKITE"))) {
            String pr = env.get("BUILDKITE_PULL_REQUEST");
            return new CiEnvironment("buildkite", env.get("BUILDKITE_BUILD_ID"), env.get("BUILDKITE_BUILD_URL"),
                    env.get("BUILDKITE_BRANCH"), pr == null || pr.equals("false") ? null : pr,
                    env.get("BUILDKITE_COMMIT"), env.get("BUILDKITE_BUILD_NUMBER"));
        }
        return null;
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : b;
    }
}
