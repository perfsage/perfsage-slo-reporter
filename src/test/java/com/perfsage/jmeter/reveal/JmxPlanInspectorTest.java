package com.perfsage.jmeter.reveal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JmxPlanInspectorTest {

    @Test
    void classicThreadGroupWithScheduler() throws Exception {
        PlanInfo p = JmxPlanInspector.inspect(Path.of("samples/demo-api-tests.jmx"), k -> null);
        assertTrue(p.planHash().matches("sha256:[0-9a-f]{64}"), p.planHash());
        assertEquals("PerfSage Demo Test Plan", p.testPlanName());
        assertEquals(1, p.threadGroups().size());
        PlanInfo.ThreadGroupInfo tg = p.threadGroups().get(0);
        assertEquals("API Performance Test", tg.name());
        assertEquals("ThreadGroup", tg.type());
        assertEquals(50, tg.threads());
        assertEquals(10.0, tg.rampUpS());
        assertEquals(300.0, tg.durationS());
        assertEquals("closed", p.declaredModel());
        assertEquals("ThreadGroup", p.executor());
        assertEquals(50, p.targetUsers());
        assertEquals(10.0, p.rampUpS());
        assertEquals(290.0, p.steadyS());
    }

    @Test
    void propertyFunctionsResolveWithDefaultsAndOverrides() throws Exception {
        Path plan = Path.of("jmeter-multi-api-test.jmx");
        PlanInfo defaults = JmxPlanInspector.inspect(plan, k -> null);
        PlanInfo.ThreadGroupInfo tg = defaults.threadGroups().get(0);
        assertEquals(10, tg.threads());
        assertEquals(20.0, tg.rampUpS());
        assertEquals("20", tg.loops());
        assertNull(tg.durationS());
        assertNull(defaults.steadyS(), "no scheduler -> steady duration unknown");

        PlanInfo overridden = JmxPlanInspector.inspect(plan, Map.of("load.threads", "40")::get);
        assertEquals(40, overridden.threadGroups().get(0).threads());
    }

    @Test
    void arrivalsAreOpenSetupAndDisabledGroupsAreExcluded(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("mixed.jmx");
        Files.writeString(f, """
                <?xml version="1.0" encoding="UTF-8"?>
                <jmeterTestPlan version="1.2" properties="5.0">
                  <hashTree>
                    <TestPlan guiclass="TestPlanGui" testclass="TestPlan" testname="Mixed" enabled="true"/>
                    <hashTree>
                      <SetupThreadGroup guiclass="SetupThreadGroupGui" testclass="SetupThreadGroup" testname="setup" enabled="true">
                        <stringProp name="ThreadGroup.num_threads">1</stringProp>
                      </SetupThreadGroup>
                      <hashTree/>
                      <ThreadGroup guiclass="ThreadGroupGui" testclass="ThreadGroup" testname="off" enabled="false">
                        <stringProp name="ThreadGroup.num_threads">999</stringProp>
                      </ThreadGroup>
                      <hashTree/>
                      <com.blazemeter.jmeter.threads.arrivals.ArrivalsThreadGroup guiclass="x" testclass="com.blazemeter.jmeter.threads.arrivals.ArrivalsThreadGroup" testname="arrivals" enabled="true">
                        <stringProp name="TargetLevel">50</stringProp>
                        <stringProp name="RampUp">60</stringProp>
                        <stringProp name="Hold">600</stringProp>
                      </com.blazemeter.jmeter.threads.arrivals.ArrivalsThreadGroup>
                      <hashTree/>
                    </hashTree>
                  </hashTree>
                </jmeterTestPlan>
                """);
        PlanInfo p = JmxPlanInspector.inspect(f, k -> null);
        assertEquals(2, p.threadGroups().size(), "disabled groups are not listed");
        assertEquals("open", p.declaredModel());
        assertEquals("com.blazemeter.jmeter.threads.arrivals.ArrivalsThreadGroup", p.executor());
        assertNull(p.targetUsers(), "arrival rate is not a user count");
        assertEquals(50.0, p.targetRps());
        assertEquals(60.0, p.rampUpS());
        assertEquals(600.0, p.steadyS());
    }

    @Test
    void unreadablePlanIsAnExplicitError(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("bad.jmx");
        Files.writeString(f, "<not-closed>");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> JmxPlanInspector.inspect(f, k -> null));
        assertTrue(e.getMessage().contains(f.toString()), e.getMessage());
    }
}
