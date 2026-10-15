package com.ruoyi.system.ai.appdata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.ruoyi.common.exception.ServiceException;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;

/**
 * 应用数据层控制面的纯逻辑测试:供给/回收语句、受限 DDL 白名单、令牌签发与校验。
 *
 * <p>需要真实栈(Postgres + PostgREST)的端到端验证见 {@link AppDataServiceLiveTest}。
 */
class AppDataServiceTest
{
    private static final String SECRET = "0123456789abcdef0123456789abcdef";

    private AppDataService service()
    {
        AppDataProperties properties = new AppDataProperties();
        properties.setEnabled(true);
        properties.setJwtSecret(SECRET);
        return new AppDataService(properties);
    }

    @Test
    void provisionStatementsCoverSchemaRoleGrantsAndReload()
    {
        String all = String.join("\n", service().provisionStatements(5));
        assertTrue(all.contains("create schema if not exists \"app_5\""), all);
        assertTrue(all.contains("create role app_5_owner nologin"), all);
        assertTrue(all.contains("grant usage on schema \"app_5\" to \"app_5_owner\""), all);
        assertTrue(all.contains("grant all on all tables in schema \"app_5\" to \"app_5_owner\""), all);
        assertTrue(all.contains("alter default privileges in schema \"app_5\" grant all on tables to \"app_5_owner\""), all);
        assertTrue(all.contains("grant \"app_5_owner\" to \"authenticator\""), all);
        assertTrue(all.contains("notify pgrst, 'reload config'"), all);
        assertTrue(all.contains("notify pgrst, 'reload schema'"), all);
        assertTrue(all.contains("pg_advisory_xact_lock"), all);
    }

    @Test
    void dropStatementsDropSchemaAndRole()
    {
        String all = String.join("\n", service().dropStatements(5));
        assertTrue(all.contains("drop schema if exists \"app_5\" cascade"), all);
        assertTrue(all.contains("revoke app_5_owner from authenticator"), all);
        assertTrue(all.contains("drop role app_5_owner"), all);
    }

    @Test
    void createTableAddsIdAndCreatedAtWhenMissing()
    {
        String sql = service().createTableSql(5, "notes",
                List.of(new AppDataColumn("content", "text", false, null)));
        assertTrue(sql.startsWith("create table \"app_5\".\"notes\""), sql);
        assertTrue(sql.contains("\"id\" bigint generated always as identity primary key"), sql);
        assertTrue(sql.contains("\"content\" text not null"), sql);
        assertTrue(sql.contains("\"created_at\" timestamptz not null default now()"), sql);
    }

    @Test
    void createTableKeepsExplicitIdAndCreatedAt()
    {
        String sql = service().createTableSql(5, "notes", List.of(
                new AppDataColumn("id", "uuid", false, "gen_random_uuid()"),
                new AppDataColumn("created_at", "timestamptz", false, null)));
        assertFalse(sql.contains("generated always as identity"), sql);
        assertEquals(1, sql.split("\"id\"", -1).length - 1, sql);
        assertEquals(1, sql.split("\"created_at\"", -1).length - 1, sql);
        assertTrue(sql.contains("\"id\" uuid not null default gen_random_uuid()"), sql);
    }

    @Test
    void identifiersAreStrictlyValidated()
    {
        AppDataService service = service();
        assertThrows(ServiceException.class, () -> service.createTableSql(5, "Notes",
                List.of(new AppDataColumn("content", "text", true, null))));
        assertThrows(ServiceException.class, () -> service.createTableSql(5, "notes; drop table x",
                List.of(new AppDataColumn("content", "text", true, null))));
        assertThrows(ServiceException.class, () -> service.createTableSql(5, "1notes",
                List.of(new AppDataColumn("content", "text", true, null))));
        assertThrows(ServiceException.class, () -> service.createTableSql(5, "a".repeat(64),
                List.of(new AppDataColumn("content", "text", true, null))));
        assertThrows(ServiceException.class, () -> service.createTableSql(0, "notes",
                List.of(new AppDataColumn("content", "text", true, null))));
    }

    @Test
    void columnTypesAndDefaultsAreWhitelisted()
    {
        AppDataService service = service();
        assertThrows(ServiceException.class, () -> service.createTableSql(5, "notes",
                List.of(new AppDataColumn("content", "varchar(255)", true, null))));
        assertThrows(ServiceException.class, () -> service.createTableSql(5, "notes",
                List.of(new AppDataColumn("content", "text", true, "'x'"))));
        assertThrows(ServiceException.class, () -> service.createTableSql(5, "notes",
                List.of(new AppDataColumn("content", "text", true, "current_user"))));
        assertThrows(ServiceException.class, () -> service.createTableSql(5, "notes", List.of(
                new AppDataColumn("content", "text", true, null),
                new AppDataColumn("content", "int", true, null))));
        assertTrue(service.createTableSql(5, "notes",
                List.of(new AppDataColumn("score", "numeric", true, "12.5"))).contains("default 12.5"));
        assertTrue(service.createTableSql(5, "notes",
                List.of(new AppDataColumn("flag", "bool", true, "TRUE"))).contains("default true"));
    }

    @Test
    void mintTokenCarriesRoleAppSubAndMode()
    {
        AppDataToken token = service().mintToken(5, 1024, "preview");
        Claims claims = Jwts.parser().setSigningKey(SECRET.getBytes(StandardCharsets.UTF_8))
                .parseClaimsJws(token.token()).getBody();
        assertEquals("app_5_owner", claims.get("role"));
        assertEquals("5", claims.get("app"));
        assertEquals("1024", claims.get("sub"));
        assertEquals("preview", claims.get("mode"));
        assertTrue(claims.getExpiration().after(new Date()));
        assertEquals(claims.getExpiration().toInstant().getEpochSecond(), token.expiresAtEpochSeconds());
    }

    @Test
    void mintTokenRejectsBadInput()
    {
        AppDataService service = service();
        assertThrows(ServiceException.class, () -> service.mintToken(0, 1, null));
        assertThrows(ServiceException.class, () -> service.mintToken(5, 0, null));
        assertThrows(ServiceException.class, () -> service.mintToken(5, 1, "admin"));

        AppDataProperties shortSecret = new AppDataProperties();
        shortSecret.setEnabled(true);
        shortSecret.setJwtSecret("too-short");
        assertThrows(ServiceException.class, () -> new AppDataService(shortSecret).mintToken(5, 1, null));
    }

    @Test
    void disabledServiceFailsFast()
    {
        AppDataService service = new AppDataService(new AppDataProperties());
        assertThrows(ServiceException.class, () -> service.provision(5));
        assertThrows(ServiceException.class, () -> service.mintToken(5, 1, null));
    }
}
