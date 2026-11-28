package com.example.edgegateway.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.example.edgegateway.WatermarkStore;
import com.example.edgegateway.mapper.ActionMapper;
import com.example.edgegateway.mapper.DataSourceMapper;
import com.example.edgegateway.mapper.JobMapper;
import com.example.edgegateway.mapper.JobRunMapper;
import com.example.edgegateway.mapper.MessageStepMapper;
import com.example.edgegateway.model.Action;
import com.example.edgegateway.model.ActionKind;
import com.example.edgegateway.model.DataSource;
import com.example.edgegateway.model.DataSourceType;
import com.example.edgegateway.model.Job;
import com.example.edgegateway.model.JobRun;
import com.example.edgegateway.model.MessageStep;
import com.example.edgegateway.service.sql.SqlDialects;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 有合并的链（合并 → 出站 → 还原）上，「断点重投」应该在入口就被拒。
 *
 * <p>背景：续跑路由会先经过合并那一段，整批被「续投跳过」后会被标成空批、被拦空批那层挡住，
 * 之后一个动作都不执行，却把原步标成 REDELIVERED——看起来修好了、实际什么都没做（2026-11-29 实测）。
 * 修法是入口拒绝：这类链的恢复只有「重跑任务」。两条用例分别压出站（信封消息）与写回（成员消息）
 * 两个位置，确认拒完之后：原步仍是 FAILED、没有新运行、没有补发请求、没有写库。</p>
 */
class BatchRedeliverCaseTest {

    private static final Long DB_DS = 1L;
    private static final Long HTTP_DS = 2L;
    private static final int STEP_READ = 1;
    private static final int STEP_MAP_BEFORE = 2;
    private static final int STEP_AGGREGATE = 3;
    private static final int STEP_OUTLET = 4;
    private static final int STEP_RESTORE = 5;
    private static final int STEP_MAP_AFTER = 6;
    private static final int STEP_WRITE = 7;
    private static final int ROWS = 3;

    @BeforeAll
    static void initEntityTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, MessageStep.class);
        TableInfoHelper.initTableInfo(assistant, JobRun.class);
        TableInfoHelper.initTableInfo(assistant, Action.class);
        TableInfoHelper.initTableInfo(assistant, Job.class);
    }

    private final DataSourceMapper dataSourceMapper = mock(DataSourceMapper.class);
    private final DataSourceManager dataSourceManager = mock(DataSourceManager.class);
    private final ActionMapper actionMapper = mock(ActionMapper.class);
    private final JobRunMapper jobRunMapper = mock(JobRunMapper.class);
    private final MessageStepMapper messageStepMapper = mock(MessageStepMapper.class);
    private final JobMapper jobMapper = mock(JobMapper.class);

    private final Map<Long, JobRun> runs = new ConcurrentHashMap<>();
    private final Map<Long, MessageStep> steps = new ConcurrentHashMap<>();
    private final List<LambdaUpdateWrapper<Job>> jobUpdates = new CopyOnWriteArrayList<>();
    private long runSeq = 1;
    private long stepSeq = 1;

    private final List<Long> watermarkPuts = new ArrayList<>();
    private final Map<String, Long> watermarkValues = new HashMap<>();
    private final MemoryWatermarkStore watermarkStore = new MemoryWatermarkStore();

    private final AtomicInteger httpCalls = new AtomicInteger();
    private final AtomicReference<String> httpResponse = new AtomicReference<>("[]");
    private final AtomicInteger httpStatus = new AtomicInteger(200);

    private HttpServer target;
    private JdbcTemplate customerJdbc;
    private Job job;
    private DefaultCamelContext context;
    private MessageHistoryService history;

    @BeforeEach
    void setUp() throws Exception {
        JdbcDataSource customerDb = new JdbcDataSource();
        customerDb.setURL("jdbc:h2:mem:batchredeliver" + System.nanoTime()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        customerDb.setUser("sa");
        customerJdbc = new JdbcTemplate(customerDb);
        customerJdbc.execute("create table po_order (id bigint primary key, order_no varchar(32))");
        customerJdbc.execute("create table po_receipt (order_no varchar(32) primary key, handle varchar(32))");
        for (int i = 1; i <= ROWS; i++) {
            customerJdbc.update("insert into po_order(id, order_no) values (?, ?)", i, "PO-" + i);
        }

        when(dataSourceManager.get(DB_DS)).thenReturn(customerDb);
        when(dataSourceManager.dialect(DB_DS)).thenReturn(SqlDialects.of(DataSourceType.MYSQL));
        DataSource db = new DataSource();
        db.setId(DB_DS);
        db.setType(DataSourceType.MYSQL);
        db.setAddress("jdbc:h2:mem:x");
        db.setAddition(Map.of("username", "sa", "password", ""));
        when(dataSourceMapper.selectById(DB_DS)).thenReturn(db);

        target = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        target.createContext("/", exchange -> {
            httpCalls.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            byte[] body = httpResponse.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(httpStatus.get(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        target.start();
        DataSource http = new DataSource();
        http.setId(HTTP_DS);
        http.setType(DataSourceType.HTTP);
        http.setAddress("http://127.0.0.1:" + target.getAddress().getPort());
        http.setAddition(Map.of());
        when(dataSourceMapper.selectById(HTTP_DS)).thenReturn(http);

        job = new Job();
        job.setId(1L);
        job.setStatus(1);
        job.setRetryCount(0);
        when(jobMapper.selectById(anyLong())).thenReturn(job);
        when(actionMapper.selectList(any())).thenReturn(List.of());

        bindInMemory();
    }

    @AfterEach
    void tearDown() {
        if (context != null) {
            try {
                context.stop();
            } catch (Exception ignored) {
                // 测试收尾
            }
        }
        if (target != null) {
            target.stop(0);
        }
    }

    // ---------- 用例一：失败在出站（信封消息） ----------

    @Test
    void redeliverOnTheEnvelopeOfAMergedChainIsRejected() throws Exception {
        httpStatus.set(500); // 首跑：出站那一步失败
        startRoutes(chain());
        assertThatThrownBy(() -> trigger()).isInstanceOf(Exception.class);
        MessageStep failed = failedStep(STEP_OUTLET);
        assertThat(httpCalls.get()).as("首跑发了 1 次整批请求，然后失败").isEqualTo(1);

        httpStatus.set(200);
        httpResponse.set(fullResponse());
        restubUpstream(failed.getRunId(), failed.getMessageId());
        assertThatThrownBy(() -> history.redeliver(failed.getId()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("合并")
                .hasMessageContaining("重跑任务");

        assertThat(httpCalls.get()).as("被拒之后也没有补发请求").isEqualTo(1);
        assertThat(messageStepMapper.selectById(failed.getId()).getStatus())
                .as("原步仍是 FAILED（没有被假装修好）").isEqualTo("FAILED");
        assertThat(runs).as("没有为这次重投新开运行").hasSize(1);
        assertThat(queryInt("select count(*) from po_receipt")).isZero();
    }

    // ---------- 用例二：失败在还原之后的写回（成员消息） ----------

    @Test
    void redeliverOnAMemberWriteStepOfAMergedChainIsRejected() throws Exception {
        // 让写回必失败：handle 列只放得下 1 个字符，替身回的是 H1/H2/H3
        customerJdbc.execute("alter table po_receipt alter column handle varchar(1)");
        httpResponse.set(fullResponse());
        startRoutes(chain());
        assertThatThrownBy(() -> trigger()).isInstanceOf(Exception.class);
        MessageStep failed = failedStep(STEP_WRITE);
        assertThat(httpCalls.get()).as("首跑发了 1 次整批请求；失败在写回").isEqualTo(1);
        assertThat(queryInt("select count(*) from po_receipt")).isZero();

        // 修好列宽：如果重投真的执行了写回，这条就会落库
        customerJdbc.execute("alter table po_receipt alter column handle varchar(32)");
        restubUpstream(failed.getRunId(), failed.getMessageId());
        assertThatThrownBy(() -> history.redeliver(failed.getId()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("合并")
                .hasMessageContaining("重跑任务");

        assertThat(queryInt("select count(*) from po_receipt")).as("不会假装补上").isZero();
        assertThat(messageStepMapper.selectById(failed.getId()).getStatus())
                .as("原步仍是 FAILED").isEqualTo("FAILED");
        assertThat(httpCalls.get()).isEqualTo(1);
    }

    // ---------- 脚手架 ----------

    private List<Action> chain() {
        return List.of(
                action(STEP_READ, ActionKind.READ_SQL, Map.of("dataSourceId", DB_DS, "businessKey", "order_no",
                        "sql", "select id, order_no from po_order where {watermark}",
                        "watermarkType", "SEQUENCE", "watermarkColumn", "id")),
                action(STEP_MAP_BEFORE, ActionKind.FIELD_MAP, Map.of("rules", List.of(
                        Map.of("sourceStep", STEP_READ, "source", "order_no", "target", "order_no"),
                        Map.of("sourceStep", STEP_READ, "source", "id", "target", "id")))),
                action(STEP_AGGREGATE, ActionKind.AGGREGATE, Map.of("bodyField", "items")),
                action(STEP_OUTLET, ActionKind.HTTP_CALL, Map.of("dataSourceId", HTTP_DS,
                        "path", "/register", "method", "POST")),
                action(STEP_RESTORE, ActionKind.ONE_TO_MANY, Map.of("mode", "restore",
                        "sourceStep", STEP_OUTLET, "resultKeyField", "code", "attachAs", "handle")),
                action(STEP_MAP_AFTER, ActionKind.FIELD_MAP, Map.of("rules", List.of(
                        Map.of("sourceStep", STEP_READ, "source", "order_no", "target", "order_no"),
                        Map.of("sourceStep", STEP_RESTORE, "source", "handle", "target", "handle")))),
                action(STEP_WRITE, ActionKind.WRITE_UPSERT, Map.of("dataSourceId", DB_DS,
                        "tableName", "po_receipt", "idempotencyKey", "order_no")));
    }

    private String fullResponse() {
        return "[{\"code\":\"PO-1\",\"handle\":\"H1\"},{\"code\":\"PO-2\",\"handle\":\"H2\"},"
                + "{\"code\":\"PO-3\",\"handle\":\"H3\"}]";
    }

    private Action action(int index, ActionKind kind, Map<String, Object> addition) {
        Action action = new Action();
        action.setActionIndex(index);
        action.setType(kind);
        action.setName(kind.name().toLowerCase() + "_" + index);
        action.setAddition(addition);
        return action;
    }

    private void startRoutes(List<Action> actions) throws Exception {
        context = new DefaultCamelContext();
        history = new MessageHistoryService(jobRunMapper, messageStepMapper, jobMapper, actionMapper,
                new ObjectMapper(), context, new JobLastRunWriter(jobMapper));
        // 重投的形状判断（源动作 / 有合并）从动作链读：把这条链给 mock
        when(actionMapper.selectList(any())).thenReturn(actions);
        RouteGenerator generator = new RouteGenerator(
                dataSourceMapper, watermarkStore, history, dataSourceManager, new ReadSqlBatcher());
        for (RouteBuilder builder : generator.build(job, actions)) {
            context.addRoutes(builder);
        }
        context.start();
    }

    private void trigger() {
        context.createProducerTemplate().requestBody("direct:job-" + job.getId(), Map.of());
    }

    private MessageStep failedStep(int step) {
        return stepsAt(runNumber(1).getId(), step).stream()
                .filter(s -> "FAILED".equals(s.getStatus()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("首跑在步骤 " + step + " 应当有一条 FAILED 行"));
    }

    private void restubUpstream(Long runId, String messageId) {
        when(messageStepMapper.selectList(any())).thenAnswer(inv -> steps.values().stream()
                .filter(s -> runId.equals(s.getRunId()) && messageId.equals(s.getMessageId()))
                .toList());
    }

    private void bindInMemory() {
        when(jobRunMapper.insert(any(JobRun.class))).thenAnswer(inv -> {
            JobRun run = inv.getArgument(0);
            run.setId(runSeq++);
            runs.put(run.getId(), run);
            return 1;
        });
        when(jobRunMapper.selectById(anyLong())).thenAnswer(inv -> runs.get((Long) inv.getArgument(0)));
        when(jobRunMapper.updateById(any(JobRun.class))).thenAnswer(inv -> {
            JobRun run = inv.getArgument(0);
            runs.put(run.getId(), run);
            return 1;
        });
        when(messageStepMapper.insert(any(MessageStep.class))).thenAnswer(inv -> {
            MessageStep step = inv.getArgument(0);
            step.setId(stepSeq++);
            steps.put(step.getId(), step);
            return 1;
        });
        when(messageStepMapper.selectById(anyLong())).thenAnswer(inv -> steps.get((Long) inv.getArgument(0)));
        when(messageStepMapper.selectList(any())).thenAnswer(inv -> new ArrayList<>(steps.values()));
        when(messageStepMapper.updateById(any(MessageStep.class))).thenAnswer(inv -> {
            MessageStep step = inv.getArgument(0);
            steps.put(step.getId(), step);
            return 1;
        });
        when(jobMapper.update(isNull(), any())).thenAnswer(inv -> {
            jobUpdates.add(inv.getArgument(1));
            return 1;
        });
    }

    private final class MemoryWatermarkStore implements WatermarkStore {
        @Override
        public long get(String key) {
            return watermarkValues.getOrDefault(key, 0L);
        }

        @Override
        public void put(String key, long value) {
            watermarkPuts.add(value);
            watermarkValues.put(key, value);
        }
    }

    private JobRun runNumber(int n) {
        List<JobRun> ordered = runs.values().stream()
                .sorted(Comparator.comparing(JobRun::getId)).toList();
        assertThat(ordered).as("第 %d 次执行已经落库", n).hasSizeGreaterThanOrEqualTo(n);
        return ordered.get(n - 1);
    }

    private List<MessageStep> stepsAt(Long runId, int step) {
        return steps.values().stream()
                .filter(s -> runId.equals(s.getRunId()) && s.getStep() == step)
                .sorted(Comparator.comparing(MessageStep::getId))
                .toList();
    }

    private int queryInt(String sql) {
        Integer value = customerJdbc.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }
}
