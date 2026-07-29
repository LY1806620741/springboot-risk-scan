package com.riskscan.core;

import com.riskscan.core.analyze.WriteConflictDetector;
import com.riskscan.core.model.ConcurrencyRisk;
import com.riskscan.core.model.ConflictPoint;
import com.riskscan.core.model.DbCall;
import com.riskscan.core.model.DbOperation;
import com.riskscan.core.model.DistributedLock;
import com.riskscan.core.model.OptimisticLockInfo;
import com.riskscan.core.model.RiskCategory;
import com.riskscan.core.model.RiskLevel;
import com.riskscan.core.model.WritePoint;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Tests for {@link WriteConflictDetector} - the core branch-conflict logic. */
public class WriteConflictDetectorTest implements TestCase {

    @Override public String name() { return "WriteConflictDetector: branch conflicts + coordination"; }

    @Override public void run() {
        // Scenario: two branches write the `users` table.
        //   branch A (UserController.updateUser) -> UserService.updateUser -> UserMapper.update   (Redisson locked)
        //   branch B (UserSchedule.dailyUserStats) -> UserService.refreshStats -> UserMapper.update (NO lock)
        DbCall aWrite = TestData.dbWrite("users", DbOperation.UPDATE, "update",
                "com.example.mapper.UserMapper", "user-service");
        DbCall bWrite = TestData.dbWrite("users", DbOperation.UPDATE, "update",
                "com.example.mapper.UserMapper", "user-service");

        WritePoint wpA = TestData.wp("com.example.controller.UserController.updateUser",
                "PutMapping", "user-service", aWrite, true, false);
        WritePoint wpB = TestData.wp("com.example.schedule.UserSchedule.dailyUserStats",
                "Scheduled", "user-service", bWrite, false, false);

        DistributedLock lockA = TestData.redissonLock("updateUser",
                "com.example.controller.UserController.updateUser", "user-service",
                "user:update:1", false, false, true, true);

        // no optimistic lock on users here
        List<OptimisticLockInfo> optLocks = Collections.emptyList();

        WriteConflictDetector.Result r = WriteConflictDetector.detect(
                Arrays.asList(wpA, wpB), Collections.singletonList(lockA), optLocks);

        // one conflict on `users`, NOT coordinated (one branch unprotected)
        Assert.assertEquals(1, r.getConflictPoints().size(), "one conflict on users");
        ConflictPoint cp = r.getConflictPoints().get(0);
        Assert.assertEquals("users", cp.getTarget(), "target=users");
        Assert.assertEquals(ConflictPoint.TargetKind.DB_TABLE, cp.getTargetKind(), "DB_TABLE");
        Assert.assertEquals(2, cp.branchCount(), "two branches");
        Assert.assertFalse(cp.isCoordinated(), "not coordinated - one branch has no lock");

        // a risk must be produced, HIGH (any unprotected)
        Assert.assertEquals(1, r.getRisks().size(), "one risk produced");
        ConcurrencyRisk risk = r.getRisks().get(0);
        Assert.assertEquals(RiskLevel.HIGH, risk.getLevel(), "unprotected -> HIGH");
        Assert.assertEquals(RiskCategory.BRANCH_CONFLICT, risk.getCategory(), "BRANCH_CONFLICT");
        Assert.assertEquals("users", risk.getRelatedTable(), "related table=users");
        Assert.assertContains(risk.getDescription(), "UserController.updateUser", "desc lists branch A");
        Assert.assertContains(risk.getDescription(), "UserSchedule.dailyUserStats", "desc lists branch B");

        // ---- Scenario 2: both branches coordinated with Redisson -> coordinated, no risk ----
        WritePoint wpA2 = TestData.wp("com.example.controller.UserController.updateUser",
                "PutMapping", "user-service", aWrite, true, false);
        WritePoint wpB2 = TestData.wp("com.example.controller.AdminController.banUser",
                "PostMapping", "user-service", bWrite, true, false);
        DistributedLock lockB2 = TestData.redissonLock("banUser",
                "com.example.controller.AdminController.banUser", "user-service",
                "user:ban:1", false, false, true, true);

        WriteConflictDetector.Result r2 = WriteConflictDetector.detect(
                Arrays.asList(wpA2, wpB2), Arrays.asList(lockA, lockB2), optLocks);
        Assert.assertEquals(1, r2.getConflictPoints().size(), "conflict point still emitted (contested)");
        Assert.assertTrue(r2.getConflictPoints().get(0).isCoordinated(), "both locked -> coordinated");
        Assert.assertEquals(0, r2.getRisks().size(), "coordinated -> no risk");

        // ---- Scenario 3: single branch writing a table -> no conflict at all ----
        WriteConflictDetector.Result r3 = WriteConflictDetector.detect(
                Collections.singletonList(wpA), Collections.singletonList(lockA), optLocks);
        Assert.assertEquals(0, r3.getConflictPoints().size(), "single branch -> no conflict");

        // ---- Scenario 4: mixed mechanisms (Redisson + CAS) -> conflict, HIGH ----
        WritePoint wpC = TestData.wp("com.example.controller.X.update", "PostMapping",
                "user-service", aWrite, true, false);
        DistributedLock casC = TestData.casLock("update",
                "com.example.controller.X.update", "user-service", "cas-state", true);
        WriteConflictDetector.Result r4 = WriteConflictDetector.detect(
                Arrays.asList(wpA2, wpC), Arrays.asList(lockA, casC), optLocks);
        Assert.assertFalse(r4.getConflictPoints().get(0).isCoordinated(), "mixed mechs -> not coordinated");
        Assert.assertEquals(RiskLevel.HIGH, r4.getRisks().get(0).getLevel(), "mixed -> HIGH");

        // ---- Scenario 5: optimistic lock on table -> coordinated (OPTIMISTIC_LOCK kind) ----
        OptimisticLockInfo usersOpt = TestData.optLock("users", "com.example.UserEntity", "user-service", "version");
        WriteConflictDetector.Result r5 = WriteConflictDetector.detect(
                Arrays.asList(wpA2, wpB2), Collections.emptyList(), Collections.singletonList(usersOpt));
        Assert.assertTrue(r5.getConflictPoints().get(0).isCoordinated(), "opt lock -> coordinated");
        Assert.assertEquals(0, r5.getRisks().size(), "opt lock coordinated -> no risk");

        // ---- Scenario 6: unknown table ignored ----
        DbCall unk = TestData.dbWrite("unknown", DbOperation.UPDATE, "u", "c", "m");
        WritePoint wpUnk = TestData.wp("e", "PostMapping", "m", unk, false, false);
        Assert.assertEquals(0,
                WriteConflictDetector.detect(Collections.singletonList(wpUnk),
                        Collections.emptyList(), Collections.emptyList()).getConflictPoints().size(),
                "unknown table -> ignored");
    }
}
