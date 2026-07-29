package com.riskscan.core;

import com.riskscan.core.util.NameUtil;

/** Tests for {@link NameUtil}. */
public class NameUtilTest implements TestCase {

    @Override public String name() { return "NameUtil: camel/snake + table inference + op inference"; }

    @Override public void run() {
        Assert.assertEquals("order", NameUtil.camelToSnake("Order"), "Order -> order");
        Assert.assertEquals("user_order", NameUtil.camelToSnake("UserOrder"), "UserOrder -> user_order");
        Assert.assertEquals("", NameUtil.camelToSnake(""), "empty -> empty");
        Assert.assertEquals("", NameUtil.camelToSnake(null), "null -> empty");

        Assert.assertEquals("order", NameUtil.inferTableNameFromMapperOrRepo("OrderMapper"), "OrderMapper -> order");
        Assert.assertEquals("user", NameUtil.inferTableNameFromMapperOrRepo("UserDao"), "UserDao -> user");
        Assert.assertEquals("user", NameUtil.inferTableNameFromMapperOrRepo("UserRepository"), "UserRepository -> user (JPA convention)");
        Assert.assertEquals("unknown", NameUtil.inferTableNameFromMapperOrRepo(null), "null -> unknown");

        Assert.assertEquals("orders", NameUtil.extractTableFromSql("SELECT * FROM orders WHERE id = 1"), "from orders");
        Assert.assertEquals("users", NameUtil.extractTableFromSql("UPDATE users SET name=?"), "update users");
        Assert.assertEquals("orders", NameUtil.extractTableFromSql("INSERT INTO orders (a) VALUES (1)"), "into orders");
        Assert.assertNull(NameUtil.extractTableFromSql("DROP TABLE x"), "no match -> null");
        Assert.assertNull(NameUtil.extractTableFromSql(null), "null sql -> null");

        Assert.assertEquals("SELECT", NameUtil.inferOperationByMethodName("findById"), "find -> SELECT");
        Assert.assertEquals("SELECT", NameUtil.inferOperationByMethodName("getUserById"), "get -> SELECT");
        Assert.assertEquals("SELECT", NameUtil.inferOperationByMethodName("listOrders"), "list -> SELECT");
        Assert.assertEquals("SELECT", NameUtil.inferOperationByMethodName("countAll"), "count -> SELECT");
        Assert.assertEquals("INSERT", NameUtil.inferOperationByMethodName("saveUser"), "save -> INSERT");
        Assert.assertEquals("INSERT", NameUtil.inferOperationByMethodName("createOrder"), "create -> INSERT");
        Assert.assertEquals("UPDATE", NameUtil.inferOperationByMethodName("updateUser"), "update -> UPDATE");
        Assert.assertEquals("UPDATE", NameUtil.inferOperationByMethodName("modifyX"), "modify -> UPDATE");
        Assert.assertEquals("DELETE", NameUtil.inferOperationByMethodName("deleteById"), "delete -> DELETE");
        Assert.assertEquals("DELETE", NameUtil.inferOperationByMethodName("removeOld"), "remove -> DELETE");
        Assert.assertEquals("UNKNOWN", NameUtil.inferOperationByMethodName("process"), "process -> UNKNOWN");
        Assert.assertEquals("UNKNOWN", NameUtil.inferOperationByMethodName(null), "null -> UNKNOWN");
    }
}
