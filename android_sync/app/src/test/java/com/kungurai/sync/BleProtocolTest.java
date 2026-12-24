package com.kungurai.sync;

import org.junit.Test;

/** Also expose the standalone pure-Java suite to the parent's Gradle unit-test run. */
public final class BleProtocolTest {
    @Test public void bleRegressionSuite() throws Exception {
        BleRobustnessTest.main(new String[0]);
    }
}
