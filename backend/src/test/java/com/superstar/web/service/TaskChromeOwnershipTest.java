package com.superstar.web.service;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Chrome 回收归属判定回归测试：只认本服务 data 目录下、chrome-profile-<taskId>-<ts> 的受管 profile，
 * 不碰用户自己的浏览器，也不认其它目录或普通 chrome-profile。
 */
class TaskChromeOwnershipTest {

    @Test
    void matchesManagedProfileEvenWithTrailingUrl() {
        Path root = Path.of(System.getProperty("user.dir"), "python-core", "data").toAbsolutePath().normalize();
        Path profile = root.resolve("chrome-profile-123-1760000000000");
        String cmd = "\"C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe\" --headless=new "
                + "--user-data-dir=" + profile + " about:blank";
        assertNotNull(TaskService.managedProfileOf(cmd, root));
        assertEquals(profile, Path.of(TaskService.managedProfileOf(cmd, root)));

        // 多线路 slot：...-1
        Path slot = root.resolve("chrome-profile-123-1760000000000-1");
        String child = "chrome --type=renderer --user-data-dir=\"" + slot + "\" --no-pre-read-main-dll";
        assertEquals(slot, Path.of(TaskService.managedProfileOf(child, root)));
    }

    @Test
    void matchesWholeFlagQuotedWithSpaces() {
        Path root = Path.of(System.getProperty("java.io.tmpdir"), "Super Star Test", "data").toAbsolutePath().normalize();
        Path profile = root.resolve("chrome-profile-7-1234567890123");
        String cmd = "chrome.exe \"--user-data-dir=" + profile + "\" about:blank";
        assertEquals(profile, Path.of(TaskService.managedProfileOf(cmd, root)));
    }

    @Test
    void neverMatchesUsersOwnChromeOrForeignDirectory() {
        Path root = Path.of(System.getProperty("user.dir"), "python-core", "data").toAbsolutePath().normalize();
        String userChrome = "chrome.exe --user-data-dir=C:\\Users\\me\\AppData\\Local\\Google\\Chrome\\User Data";
        assertNull(TaskService.managedProfileOf(userChrome, root));

        Path sibling = root.getParent().resolve("other").resolve("chrome-profile-123-1760000000000");
        assertNull(TaskService.managedProfileOf("chrome --user-data-dir=" + sibling, root));

        Path unprefixed = root.resolve("chrome-profile");
        assertNull(TaskService.managedProfileOf("chrome --user-data-dir=" + unprefixed, root));

        Path badSuffix = root.resolve("chrome-profile-123-not-a-timestamp");
        assertNull(TaskService.managedProfileOf("chrome --user-data-dir=" + badSuffix, root));

        assertNull(TaskService.managedProfileOf("chrome.exe --no-first-run", root));
    }
}
