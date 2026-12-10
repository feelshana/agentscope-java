package io.agentscope.dataagent.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.dataagent.dataset.DataSourceIntrospector;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.DatasetImportService;
import io.agentscope.dataagent.dataset.DatasetService;
import io.agentscope.dataagent.dataset.DatasetStoreProperties;
import io.agentscope.dataagent.dataset.DemoDataService;
import io.agentscope.dataagent.dataset.ExternalDataSourceAccess;
import io.agentscope.dataagent.dataset.ExternalDataSourcePolicy;
import io.agentscope.dataagent.dataset.ExternalDataSourceService;
import io.agentscope.dataagent.dataset.IamGroupAuthorization;
import io.agentscope.dataagent.dataset.KnowledgeBaseAccessService;
import io.agentscope.dataagent.dataset.KnowledgeBaseOperations;
import io.agentscope.dataagent.dataset.MdlWorkspaceReader;
import io.agentscope.dataagent.dataset.TableProvisioner;
import io.agentscope.dataagent.dataset.parser.SchemaGenerationService;
import io.agentscope.dataagent.tools.data.InMemoryDataSourceRegistry;
import io.agentscope.dataagent.web.auth.AuthSettings;
import io.agentscope.dataagent.web.auth.JwtService;
import io.agentscope.dataagent.web.auth.UserStore;
import io.agentscope.dataagent.web.config.SecurityConfig;
import io.agentscope.dataagent.web.persistence.jpa.DatasetEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupRepository;
import io.agentscope.dataagent.web.persistence.jpa.DatasetKnowledgeRepository;
import io.agentscope.dataagent.web.persistence.jpa.DatasetRelationRepository;
import io.agentscope.dataagent.web.persistence.jpa.DatasetRepository;
import io.agentscope.dataagent.web.persistence.jpa.ExternalDataSourceEntity;
import io.agentscope.dataagent.web.persistence.jpa.ExternalDataSourceGrantRepository;
import io.agentscope.dataagent.web.persistence.jpa.ExternalDataSourceRepository;
import io.agentscope.dataagent.web.persistence.jpa.JpaUserStore;
import io.agentscope.dataagent.web.persistence.jpa.KnowledgeBaseGrantRepository;
import io.agentscope.dataagent.web.persistence.jpa.SemanticBusinessRuleRepository;
import io.agentscope.dataagent.web.persistence.jpa.SemanticViewRepository;
import io.agentscope.dataagent.web.persistence.jpa.UserEntity;
import io.agentscope.dataagent.web.persistence.jpa.UserEntityRepository;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Real HTTP, repositories, transactions and source lock; only external DB is stubbed. */
@SpringBootTest(
        classes = SharedDataSourceHttpTest.App.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:source135;DB_CLOSE_DELAY=-1;MODE=MySQL;LOCK_TIMEOUT=10000",
            "spring.datasource.driver-class-name=org.h2.Driver",
            "spring.datasource.username=sa",
            "spring.datasource.password=",
            "spring.jpa.hibernate.ddl-auto=create-drop",
            "spring.sql.init.mode=never",
            "dataagent.jwt.secret=test-data-source-secret-at-least-32-characters-long"
        })
class SharedDataSourceHttpTest {
    @Configuration
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = UserEntity.class)
    @EnableJpaRepositories(basePackageClasses = UserEntityRepository.class)
    @Import({
        SecurityConfig.class,
        AuthSettings.class,
        JwtService.class,
        ExternalDataSourceController.class,
        ExternalDataSourceAccess.class,
        ExternalDataSourceService.class,
        ExternalDataSourcePolicy.class
    })
    static class App {
        @Bean
        UserStore users(UserEntityRepository repository) {
            return new JpaUserStore(repository, false);
        }

        @Bean
        DemoDataService demo() {
            return mock(DemoDataService.class);
        }

        @Bean
        DataSourceIntrospector introspector() {
            var reader = mock(DataSourceIntrospector.class);
            when(reader.listSchemas(org.mockito.ArgumentMatchers.any()))
                    .thenReturn(List.of("sales"));
            when(reader.validatedUrl(any()))
                    .thenAnswer(
                            call ->
                                    call.getArgument(0, ExternalDataSourceEntity.class)
                                            .getJdbcUrl());
            return reader;
        }

        @Bean
        InMemoryDataSourceRegistry dataSourceRegistry() {
            return new InMemoryDataSourceRegistry(List.of());
        }

        @Bean
        DatasetService datasetService(
                DatasetRepository datasets,
                DatasetGroupRepository groups,
                DatasetKnowledgeRepository knowledge,
                SemanticViewRepository views,
                SemanticBusinessRuleRepository rules,
                ExternalDataSourceRepository sources,
                DataSourceIntrospector introspector,
                DatasetRelationRepository relations,
                InMemoryDataSourceRegistry registry,
                KnowledgeBaseGrantRepository knowledgeGrants,
                UserStore users,
                ExternalDataSourceAccess sourceAccess,
                PlatformTransactionManager transactions) {
            var operations = mock(KnowledgeBaseOperations.class);
            return new DatasetService(
                    datasets,
                    groups,
                    knowledge,
                    views,
                    rules,
                    sources,
                    introspector,
                    relations,
                    registry,
                    mock(TableProvisioner.class),
                    List.of(),
                    mock(DatasetStoreProperties.class),
                    new ObjectMapper(),
                    mock(DatasetImportService.class),
                    new SchemaGenerationService(Optional.empty()),
                    mock(MdlWorkspaceReader.class),
                    new KnowledgeBaseAccessService(
                            groups,
                            knowledgeGrants,
                            users,
                            operations,
                            mock(IamGroupAuthorization.class)),
                    operations,
                    null,
                    sourceAccess,
                    null,
                    transactions);
        }
    }

    @Value("${local.server.port}")
    int port;

    @Autowired UserEntityRepository users;
    @Autowired ExternalDataSourceRepository sources;
    @Autowired ExternalDataSourceGrantRepository grants;
    @Autowired DatasetRepository datasets;
    @Autowired DatasetGroupRepository groups;
    @Autowired DatasetService datasetService;
    @Autowired DataSourceIntrospector introspector;
    @Autowired InMemoryDataSourceRegistry registry;
    @Autowired ExternalDataSourceAccess access;
    @Autowired ExternalDataSourceService service;
    @Autowired PlatformTransactionManager transactions;
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtService jwt;
    final ObjectMapper json = new ObjectMapper();
    final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void reset() {
        datasets.deleteAll();
        groups.deleteAll();
        registry.list().forEach(source -> registry.remove(source.id()));
        grants.deleteAll();
        sources.deleteAll();
        users.deleteAll();
        jdbc.update("delete from dataagent_datasource_audit");
        user("owner", "创建人", "user");
        user("use", "使用者", "user");
        user("manager", "维护者", "user");
        user("outsider", "其他人", "user");
        user("admin", "管理员", "user,admin");
    }

    void user(String id, String name, String roles) {
        var u = new UserEntity(id, id, "unused", roles);
        u.setDisplayName(name);
        users.save(u);
    }

    String create(String actor) throws Exception {
        var response = call(actor, "POST", "", connection("销售库", "secret", "db.internal"));
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).doesNotContain("secret", "password");
        return json.readTree(response.body()).path("id").asText();
    }

    Map<String, Object> connection(String name, String password, String host) {
        return Map.of(
                "name",
                name,
                "host",
                host,
                "port",
                3306,
                "database",
                "sales",
                "username",
                "reader",
                "password",
                password,
                "kind",
                "mysql");
    }

    HttpResponse<String> call(String actor, String method, String path, Object body)
            throws Exception {
        var request =
                HttpRequest.newBuilder(
                                URI.create("http://localhost:" + port + "/api/datasources" + path))
                        .header(
                                "Authorization",
                                "Bearer " + jwt.generate(actor, actor, List.of("user")))
                        .header("Content-Type", "application/json")
                        .method(
                                method,
                                body == null
                                        ? HttpRequest.BodyPublishers.noBody()
                                        : HttpRequest.BodyPublishers.ofString(
                                                json.writeValueAsString(body)))
                        .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    void grant(String id, String user, String role) throws Exception {
        assertThat(
                        call("owner", "PUT", "/" + id + "/members/" + user, Map.of("role", role))
                                .statusCode())
                .isEqualTo(200);
    }

    @Test
    void globalAdminHasCreatorAuthorityWithoutAnExplicitGrant() throws Exception {
        String id = create("owner");
        JsonNode view = json.readTree(call("admin", "GET", "", null).body()).get(0);
        assertThat(view.path("canManage").asBoolean()).isTrue();
        assertThat(view.path("canGovern").asBoolean()).isTrue();
        assertThat(view.path("shared").asBoolean()).isFalse();
        assertThat(
                        call("admin", "PUT", "/" + id, connection("管理员改名", "", "db.internal"))
                                .statusCode())
                .isEqualTo(200);
        assertThat(
                        call("admin", "PUT", "/" + id + "/members/use", Map.of("role", "USE"))
                                .statusCode())
                .isEqualTo(200);
        assertThat(call("admin", "DELETE", "/" + id + "/members/use", null).statusCode())
                .isEqualTo(200);
        assertThat(
                        call("admin", "PUT", "/" + id + "/enabled", Map.of("enabled", false))
                                .statusCode())
                .isEqualTo(200);
        assertThat(call("admin", "DELETE", "/" + id, null).statusCode()).isEqualTo(200);
        assertThat(sources.existsById(id)).isFalse();
    }

    @Test
    void databaseDefaultEnablesLegacyInsertsWithoutChangingExplicitlyDisabledSources() {
        jdbc.update(
                "INSERT INTO dataagent_external_datasource (datasource_id, owner_id, name, kind,"
                        + " jdbc_url, sampling) VALUES (?, ?, ?, ?, ?, ?)",
                "legacy-default",
                "owner",
                "旧连接",
                "mysql",
                "jdbc:mysql://db.internal/test",
                true);
        jdbc.update(
                "INSERT INTO dataagent_external_datasource (datasource_id, owner_id, name, kind,"
                        + " jdbc_url, sampling, enabled) VALUES (?, ?, ?, ?, ?, ?, ?)",
                "explicit-disabled",
                "owner",
                "已停用连接",
                "mysql",
                "jdbc:mysql://db.internal/test",
                true,
                false);
        assertThat(sources.findById("legacy-default").orElseThrow().isEnabled()).isTrue();
        assertThat(sources.findById("explicit-disabled").orElseThrow().isEnabled()).isFalse();
        assertThat(access.requireUse("owner", "legacy-default").isEnabled()).isTrue();
        assertThatThrownBy(() -> access.requireUse("owner", "explicit-disabled"))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("已停用");
    }

    @Test
    void independentDuplicateEndpointsAndUseRoleNeverExposeConfiguration() throws Exception {
        String id = create("owner");
        String other = create("outsider");
        assertThat(other).isNotEqualTo(id);
        assertThat(json.readTree(call("use", "GET", "", null).body())).isEmpty();
        assertThat(call("use", "GET", "/" + id + "/schemas", null).statusCode()).isEqualTo(404);
        grant(id, "use", "USE");
        var list = call("use", "GET", "", null);
        assertThat(list.body()).doesNotContain("db.internal", "reader", "secret");
        assertThat(json.readTree(list.body()).get(0).path("shared").asBoolean()).isTrue();
        assertThat(call("use", "GET", "/" + id + "/schemas", null).statusCode()).isEqualTo(200);
        assertThat(call("use", "PUT", "/" + id, connection("越权", "", "db.internal")).statusCode())
                .isEqualTo(403);
        assertThat(
                        call(
                                        "use",
                                        "POST",
                                        "/test-connection?sourceId=" + id,
                                        connection("借密码", "", "elsewhere.internal"))
                                .statusCode())
                .isEqualTo(403);
        assertThat(call("use", "GET", "/" + id + "/members", null).statusCode()).isEqualTo(403);
        assertThat(call("use", "DELETE", "/" + id, null).statusCode()).isEqualTo(403);
        assertThat(call("use", "PUT", "/" + id + "/enabled", Map.of("enabled", false)).statusCode())
                .isEqualTo(403);
    }

    @Test
    void managerConfiguresButCannotGovernOrRemoveFixedOwnerAdminRights() throws Exception {
        String id = create("owner");
        grant(id, "manager", "MANAGE");
        assertThat(
                        call(
                                        "manager",
                                        "PUT",
                                        "/" + id,
                                        connection("维护者改名", "rotated", "db.internal"))
                                .statusCode())
                .isEqualTo(200);
        assertThat(sources.findById(id).orElseThrow().getPassword()).isEqualTo("rotated");
        assertThat(
                        call("manager", "PUT", "/" + id + "/members/use", Map.of("role", "USE"))
                                .statusCode())
                .isEqualTo(403);
        assertThat(call("manager", "DELETE", "/" + id, null).statusCode()).isEqualTo(403);
        for (String fixed : List.of("owner", "admin"))
            assertThat(call("owner", "DELETE", "/" + id + "/members/" + fixed, null).statusCode())
                    .isEqualTo(400);
        var directory =
                call(
                        "owner",
                        "GET",
                        "/"
                                + id
                                + "/member-users?search="
                                + java.net.URLEncoder.encode(
                                        "使用", java.nio.charset.StandardCharsets.UTF_8),
                        null);
        assertThat(directory.statusCode()).isEqualTo(200);
        assertThat(json.readTree(directory.body()).path("total").asInt()).isEqualTo(1);
        assertThat(call("owner", "GET", "/" + id + "/member-users?size=1000", null).statusCode())
                .isEqualTo(400);
    }

    void bind(String id) {
        var dataset = new DatasetEntity();
        dataset.setId("bound");
        dataset.setOwnerId("use");
        dataset.setGroupId("kb");
        dataset.setName("订单");
        dataset.setSchemaName("sales");
        dataset.setTableName("orders");
        dataset.setOrigin("datasource");
        dataset.setExternalDataSourceId(id);
        datasets.save(dataset);
    }

    @Test
    void revocationKeepsBindingButDisableStopsReadsAndBoundTargetCannotChange() throws Exception {
        String id = create("owner");
        grant(id, "use", "USE");
        bind(id);
        assertThat(call("owner", "DELETE", "/" + id + "/members/use", null).statusCode())
                .isEqualTo(200);
        assertThat(call("use", "GET", "/" + id + "/schemas", null).statusCode()).isEqualTo(404);
        access.requireBindingsActive("kb");
        assertThat(datasets.existsById("bound")).isTrue();
        assertThat(call("admin", "DELETE", "/" + id, null).statusCode()).isEqualTo(409);
        assertThat(
                        call("admin", "PUT", "/" + id, connection("不换目标", "", "other.internal"))
                                .statusCode())
                .isEqualTo(409);
        assertThat(
                        call(
                                        "admin",
                                        "POST",
                                        "/test-connection?sourceId=" + id,
                                        connection("借密码", "", "other.internal"))
                                .statusCode())
                .isEqualTo(409);
        assertThat(
                        call("owner", "PUT", "/" + id + "/enabled", Map.of("enabled", false))
                                .statusCode())
                .isEqualTo(200);
        assertThat(call("admin", "GET", "/" + id + "/schemas", null).statusCode()).isEqualTo(409);
        assertThatThrownBy(() -> access.requireBindingsActive("kb"))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("停用");
        assertThat(
                        call("admin", "PUT", "/" + id + "/enabled", Map.of("enabled", true))
                                .statusCode())
                .isEqualTo(200);
        access.requireBindingsActive("kb");
    }

    String storedPassword(String id) {
        return jdbc.queryForObject(
                "select password from dataagent_external_datasource where datasource_id = ?",
                String.class,
                id);
    }

    @Test
    void existingPlaintextPasswordSurvivesConfigurationEditsWithoutExposure() throws Exception {
        String id = create("owner");
        assertThat(storedPassword(id)).isEqualTo("secret");
        jdbc.update(
                "update dataagent_external_datasource set password = ? where datasource_id = ?",
                "legacy-secret",
                id);
        assertThat(sources.findById(id).orElseThrow().getPassword()).isEqualTo("legacy-secret");
        assertThat(call("owner", "GET", "", null).body()).doesNotContain("secret", "password");
        var response = call("owner", "PUT", "/" + id, connection("只改名称", "", "db.internal"));
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).doesNotContain("secret", "password");
        assertThat(storedPassword(id)).isEqualTo("legacy-secret");
        assertThat(jdbc.queryForList("select * from dataagent_datasource_audit").toString())
                .doesNotContain("secret", "db.internal", "reader");
    }

    @Test
    void associationQueuedBehindRevocationRechecksRealGrantAfterSourceLock() throws Exception {
        String id = create("owner");
        grant(id, "use", "USE");
        var tx = new TransactionTemplate(transactions);
        var held = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var queued = new CountDownLatch(1);
        AtomicReference<Throwable> denied = new AtomicReference<>();
        var pool = Executors.newFixedThreadPool(2);
        try {
            var revoke =
                    pool.submit(
                            () ->
                                    tx.executeWithoutResult(
                                            s -> {
                                                access.lock(id);
                                                service.revoke("owner", id, "use");
                                                held.countDown();
                                                try {
                                                    if (!release.await(5, TimeUnit.SECONDS))
                                                        throw new IllegalStateException(
                                                                "release timeout");
                                                } catch (InterruptedException e) {
                                                    throw new IllegalStateException(e);
                                                }
                                            }));
            assertThat(held.await(5, TimeUnit.SECONDS)).isTrue();
            var association =
                    pool.submit(
                            () -> {
                                try {
                                    tx.executeWithoutResult(
                                            s -> {
                                                queued.countDown();
                                                access.requireUseLocked("use", access.lock(id));
                                            });
                                } catch (Throwable failure) {
                                    denied.set(failure);
                                }
                            });
            assertThat(queued.await(5, TimeUnit.SECONDS)).isTrue();
            release.countDown();
            revoke.get(5, TimeUnit.SECONDS);
            association.get(5, TimeUnit.SECONDS);
            assertThat(denied.get())
                    .isInstanceOf(DatasetException.class)
                    .hasMessageContaining("未授权");
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void associationRejectsMetadataReadFromReconfiguredSource() throws Exception {
        String source = create("owner");
        groups.save(new DatasetGroupEntity("kb", "owner", "测试", null));
        whileReadingOrders(
                () -> associateOrders("owner", source),
                paused -> {
                    assertThat(
                                    call(
                                                    "owner",
                                                    "PUT",
                                                    "/" + source,
                                                    connection("销售库", "secret", "new-db.internal"))
                                            .statusCode())
                            .isEqualTo(200);
                    paused.resume().countDown();
                    assertThatThrownBy(() -> paused.result().get(5, TimeUnit.SECONDS))
                            .hasRootCauseMessage("读取期间数据源配置已变更，请重试");
                    assertThat(datasets.findByGroupId("kb")).isEmpty();
                    assertThat(registry.list()).isEmpty();
                });
    }

    @Test
    void associationRejectsDuplicateCommittedDuringMetadataRead() throws Exception {
        String source = create("owner");
        groups.save(new DatasetGroupEntity("kb", "owner", "测试", null));
        whileReadingOrders(
                () -> associateOrders("owner", source),
                paused -> {
                    var saved = associateOrders("owner", source);
                    paused.resume().countDown();
                    assertThatThrownBy(() -> paused.result().get(5, TimeUnit.SECONDS))
                            .hasRootCauseMessage("Dataset name already exists: orders");
                    assertThat(datasets.findByGroupId("kb"))
                            .extracting(DatasetEntity::getId)
                            .containsExactly(saved.get(0).getId());
                    assertThat(registry.list()).hasSize(1);
                    assertThat(groups.findById("kb").orElseThrow().getModelingRevision())
                            .isEqualTo(1);
                });
    }

    @Test
    void associationRejectsGrantRevokedDuringMetadataRead() throws Exception {
        String source = create("owner");
        grant(source, "use", "USE");
        groups.save(new DatasetGroupEntity("kb", "use", "测试", null));
        whileReadingOrders(
                () -> associateOrders("use", source),
                paused -> {
                    service.revoke("owner", source, "use");
                    paused.resume().countDown();
                    assertThatThrownBy(() -> paused.result().get(5, TimeUnit.SECONDS))
                            .hasRootCauseMessage("数据源不存在或未授权");
                    assertThat(datasets.findByGroupId("kb")).isEmpty();
                });
    }

    @Test
    void sampleRefreshKeepsPreviousSampleWhenSamplingIsDisabledMidRead() throws Exception {
        String source = create("owner");
        groups.save(new DatasetGroupEntity("kb", "owner", "测试", null));
        when(introspector.listColumns(any(), eq("sales"), eq("orders")))
                .thenReturn(List.of(new DataSourceIntrospector.ColumnInfo("id", "BIGINT", "")));
        var saved = associateOrders("owner", source).get(0);
        var connection = mock(Connection.class);
        var statement = mock(Statement.class);
        when(introspector.open(any())).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(any())).thenReturn(mock(ResultSet.class));
        whileReadingOrders(
                () -> datasetService.refreshSample("owner", saved.getId()),
                paused -> {
                    var request = new HashMap<>(connection("销售库", "", "db.internal"));
                    request.put("sampling", false);
                    assertThat(call("owner", "PUT", "/" + source, request).statusCode())
                            .isEqualTo(200);
                    paused.resume().countDown();
                    assertThatThrownBy(() -> paused.result().get(5, TimeUnit.SECONDS))
                            .hasRootCauseMessage("读取期间数据源配置已变更，请重试");
                    assertThat(
                                    datasets.findById(saved.getId())
                                            .orElseThrow()
                                            .getSampleSummaryJson())
                            .isEqualTo(saved.getSampleSummaryJson());
                });
    }

    private List<DatasetEntity> associateOrders(String actor, String source) {
        return datasetService.associateTables(
                actor, "kb", source, "sales", List.of("orders"), false);
    }

    private record PausedRead<T>(Future<T> result, CountDownLatch resume) {}

    @FunctionalInterface
    private interface DuringRead<T> {
        void run(PausedRead<T> paused) throws Exception;
    }

    private <T> void whileReadingOrders(Callable<T> operation, DuringRead<T> duringRead)
            throws Exception {
        var reading = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var first = new AtomicBoolean(true);
        when(introspector.listColumns(any(), eq("sales"), eq("orders")))
                .thenAnswer(
                        ignored -> {
                            assertThat(
                                            TransactionSynchronizationManager
                                                    .isActualTransactionActive())
                                    .isFalse();
                            if (first.getAndSet(false)) {
                                reading.countDown();
                                assertThat(resume.await(10, TimeUnit.SECONDS)).isTrue();
                            }
                            return List.of(
                                    new DataSourceIntrospector.ColumnInfo("id", "BIGINT", ""));
                        });
        var worker = Executors.newSingleThreadExecutor();
        try {
            var result = worker.submit(operation);
            assertThat(reading.await(5, TimeUnit.SECONDS)).isTrue();
            duringRead.run(new PausedRead<>(result, resume));
        } finally {
            resume.countDown();
            worker.shutdownNow();
        }
    }
}
