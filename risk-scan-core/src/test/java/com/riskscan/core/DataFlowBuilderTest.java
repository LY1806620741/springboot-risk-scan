package com.riskscan.core;

import com.riskscan.core.analyze.DataFlowBuilder;
import com.riskscan.core.model.CallChain;
import com.riskscan.core.model.CallChainNode;
import com.riskscan.core.model.DataFlow;
import com.riskscan.core.model.DbCall;
import com.riskscan.core.model.DbOperation;
import com.riskscan.core.model.EntryPoint;
import com.riskscan.core.model.WritePoint;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Tests for {@link DataFlowBuilder}. */
public class DataFlowBuilderTest implements TestCase {

    @Override public String name() { return "DataFlowBuilder: tree paths + conflict peers"; }

    @Override public void run() {
        EntryPoint epA = new EntryPoint("placeOrder", "com.example.OrderController", "PostMapping", "order-service");
        EntryPoint epB = new EntryPoint("cancelOrder", "com.example.OrderController", "PostMapping", "order-service");

        DbCall orderInsert = TestData.dbWrite("orders", DbOperation.INSERT, "insert",
                "com.example.OrderMapper", "order-service");
        DbCall userUpdate = TestData.dbWrite("users", DbOperation.UPDATE, "update",
                "com.example.UserMapper", "order-service");

        // Build a tree: placeOrder -> UserOrderService.placeOrderWithUserUpdate -> {UserMapper.update, OrderMapper.insert}
        CallChainNode root = new CallChainNode(
                "com.example.OrderController.placeOrder", "placeOrder", "order-service", null, false);
        CallChainNode svc = new CallChainNode(
                "com.example.UserOrderService.placeOrderWithUserUpdate", "placeOrderWithUserUpdate",
                "order-service", null, false);
        CallChainNode userLeaf = new CallChainNode(
                "com.example.mapper.UserMapper.update", "update", "order-service", userUpdate, false);
        CallChainNode orderLeaf = new CallChainNode(
                "com.example.mapper.OrderMapper.insert", "insert", "order-service", orderInsert, false);
        root.addChild(svc);
        svc.addChild(userLeaf);
        svc.addChild(orderLeaf);

        CallChain chainA = new CallChain(epA.key(), Arrays.asList(userUpdate, orderInsert), root);

        // epB also writes users -> conflict peer on users for epA
        DbCall userUpdateB = TestData.dbWrite("users", DbOperation.UPDATE, "update",
                "com.example.UserMapper", "user-service");
        WritePoint wpA = TestData.wp(epA.key(), "PostMapping", "order-service", userUpdate, false, false);
        WritePoint wpB = TestData.wp(epB.key(), "PostMapping", "user-service", userUpdateB, false, false);

        List<DataFlow> flows = DataFlowBuilder.build(
                Arrays.asList(epA, epB), Collections.singletonList(chainA), Arrays.asList(wpA, wpB));

        // tree has 2 DB leaves -> 2 flows
        Assert.assertEquals(2, flows.size(), "one flow per DB leaf");

        DataFlow userFlow = flows.stream()
                .filter(f -> f.getSink().getTableName().equals("users")).findFirst().orElseThrow();
        Assert.assertEquals(3, userFlow.getPath().size(), "path: placeOrder -> svc -> update");
        Assert.assertEquals("com.example.OrderController.placeOrder", userFlow.getPath().get(0), "root is entry");
        Assert.assertEquals(epA.key(), userFlow.getEntryPoint().key(), "entry point = epA");
        Assert.assertTrue(userFlow.hasConflict(), "users written by epB too -> conflict peer");
        Assert.assertTrue(userFlow.getConflictPeers().contains(epB.key()), "peer list contains epB");

        DataFlow orderFlow = flows.stream()
                .filter(f -> f.getSink().getTableName().equals("orders")).findFirst().orElseThrow();
        Assert.assertFalse(orderFlow.hasConflict(), "orders written only by epA -> no conflict peer");

        // ---- flat fallback (no tree) ----
        CallChain flat = new CallChain(epB.key(), Collections.singletonList(userUpdateB), null);
        List<DataFlow> flatFlows = DataFlowBuilder.build(
                Collections.singletonList(epB), Collections.singletonList(flat),
                Arrays.asList(wpA, wpB));
        Assert.assertEquals(1, flatFlows.size(), "flat -> one flow per dbcall");
        DataFlow ff = flatFlows.get(0);
        Assert.assertEquals(2, ff.getPath().size(), "flat path = [entry, sink]");
        Assert.assertTrue(ff.hasConflict(), "flat flow still detects conflict peer (epA)");
    }
}
