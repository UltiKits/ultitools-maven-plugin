package com.ultikits.apiversion;

import junit.framework.TestCase;

public class ApiLevelTest extends TestCase {
    public void testLevelsRoundTripOnBothSidesOfTheNewScheme() {
        Object[][] levels = {{"6.2.1", 621}, {"7.0.0", 700}, {"7.7.2", 772}, {"7.9.0", 790},
                {"7.10.0", 71000}, {"7.10.1", 71001}, {"7.11.0", 71100}, {"8.0.0", 80000}};
        for (Object[] level : levels) {
            assertEquals(level[1], ApiLevel.of((String) level[0]));
            assertEquals(level[0], ApiLevel.version((Integer) level[1]));
        }
        assertEquals(71000, ApiLevel.of("7.10.0-SNAPSHOT"));
    }

    public void testNumbersThatAreNoLevelHaveNoVersion() {
        // 7100 and 800 are the tempting spellings of 7.10.0 and 8.0.0; 26 is a Paper api-version.
        for (int level : new int[] {-1, 0, 26, 800, 7100, 70900, 7910, 100000}) {
            assertNull(String.valueOf(level), ApiLevel.version(level));
        }
        for (String version : new String[] {"7.9.10", "7", "7.9", "7.9.0-rc.1", "6.0.0.202307282119"}) {
            assertEquals(version, -1, ApiLevel.of(version));
        }
    }
}
