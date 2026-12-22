package com.perfsage.jmeter.reveal;

import java.util.List;

/**
 * What a JMeter test plan declares about its load: thread groups and the derived Run Context
 * {@code load_profile} fields. Null means unknown (an unresolved expression or a mixed plan).
 *
 * @param planHash      {@code sha256:<hex>} of the plan file bytes
 * @param declaredModel {@code open}, {@code closed} or {@code unknown}, from the thread-group types only
 */
public record PlanInfo(String planHash, String testPlanName, List<ThreadGroupInfo> threadGroups, String declaredModel,
                       String executor, Integer targetUsers, Double targetRps, Double rampUpS, Double steadyS) {

    /**
     * One enabled thread group.
     *
     * @param kind {@code closed}, {@code open}, {@code setup} or {@code teardown}
     */
    public record ThreadGroupInfo(String name, String type, String kind, Integer threads, Double targetRps,
                                  Double rampUpS, Double durationS, Double delayS, String loops, Boolean scheduler) {
    }
}
