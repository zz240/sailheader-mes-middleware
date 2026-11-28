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
 * 一个可复现的案例（文档 {@code features/reliability} 的「一批 8 条、第 4 步失败」就出自这里）：
 * 读库一批 8 条 → 映射 → 映射 → HTTP（第 4 步，对 {@code PO-7} 返回 500）→ 写回。
 *
 * <p>要钉住三件文档里写错过或没写的事：</p>
 * <ol>
 *   <li><b>同批排在失败消息后面的消息照常跑完</b>——「失败即停」只管失败那条消息自己的后续步骤；</li>
 *   <li><b>断点重投只补那一条，水位不推进</b>，而它那次新运行以 SUCCESS 结束，会把任务的「最近运行」写成成功；</li>
 *   <li><b>下一次完整运行仍然从旧水位整批重读重发</b>，水位只由「一次完整成功、走完整个批」推进。</li>
 * </ol>
 */
class BatchFailureRecoveryCaseTest {

    private static final Long DB_DS = 1L;
    private static final Long HTTP_DS = 2L;
    private static final int STEP_READ = 1;
    private static final int STEP_MAP = 2;
    private static final int STEP_MAP_AGAIN = 3;
    private static final int STEP_CALL = 4;
    private static final int STEP_WRITE = 5;
    private static final int ROWS = 8;
    private static final String FAILING_ORDER = "PO-7";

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
    private final List<String> httpRequests = new CopyOnWriteArrayList<>();
    /** 请求体里含这个单号就回 500；{@code null} = 全部回 200。 */
    private final AtomicReference<String> failOrder = new AtomicReference<>(FAILING_ORDER);

    private HttpServer target;
    private JdbcTemplate customerJdbc;
    private Job job;
    private DefaultCamelContext context;
    private MessageHistoryService history;

    @BeforeEach
    void setUp() throws Exception {
        JdbcDataSource customerDb = new JdbcDataSource();
        customerDb.setURL("jdbc:h2:mem:batchcase" + System.nanoTime()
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
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            httpRequests.add(body);
            String failing = failOrder.get();
            boolean fail = failing != null && body.contains(failing);
            String payload = fail ? "{\"code\":\"E500\"}" : "{\"code\":\"0\"}";
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(fail ? 500 : 200, bytes.length);
            exchange.getResponseBody().write(bytes);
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
                // 测试收尾：停不掉也不影响断言
            }
        }
        if (target != null) {
            target.stop(0);
        }
    }

    // ---------- 案例一：同批后面的消息照跑 ----------

    @Test
    void messagesAfterTheFailingOneStillRun() throws Exception {
        startRoutes(chain());
        assertThatThrownBy(() -> trigger()).isInstanceOf(Exception.class);

        JobRun run = runNumber(1);
        assertThat(run.getStatus()).isEqualTo("FAILED");
        assertThat(httpCalls.get()).as("8 条都走到了第 4 步（包括失败那条之后的 PO-8）").isEqualTo(ROWS);
        List<MessageStep> callSteps = stepsAt(run.getId(), STEP_CALL);
        assertThat(callSteps).as("第 4 步：8 条各一行").hasSize(ROWS);
        assertThat(callSteps).filteredOn(s -> "FAILED".equals(s.getStatus()))
                .as("只有 PO-7 那一条失败").hasSize(1);
        assertThat(stepsAt(run.getId(), STEP_WRITE)).as("第 5 步：成功的那 7 条都写了回").hasSize(ROWS - 1);
        assertThat(queryInt("select count(*) from po_receipt")).isEqualTo(ROWS - 1);
        assertThat(queryString("select order_no from po_receipt where order_no = 'PO-7'")).isNull();
        assertThat(watermarkPuts).as("整批没走完，水位不推进").isEmpty();
    }

    // ---------- 案例二：断点重投补一条，水位不动 ----------

    @Test
    void redeliverFixesOneMessageButNeverMovesTheWatermark() throws Exception {
        startRoutes(chain());
        assertThatThrownBy(() -> trigger()).isInstanceOf(Exception.class);
        MessageStep failed = failedCallStep();

        failOrder.set(null); // 修好目标端
        restubUpstream(failed.getRunId(), failed.getMessageId());
        history.redeliver(failed.getId());

        assertThat(messageStepMapper.selectById(failed.getId()).getStatus())
                .as("原步标 REDELIVERED（它自己那条已修好）").isEqualTo("REDELIVERED");
        JobRun second = runNumber(2);
        assertThat(second.getStatus()).as("重投是新的一次运行，且它自己成功了").isEqualTo("SUCCESS");
        assertThat(stepsAt(second.getId(), STEP_CALL)).as("新运行只含这一条消息").hasSize(1);
        assertThat(queryString("select order_no from po_receipt where order_no = 'PO-7'"))
                .as("目标端那条补上了").isEqualTo("PO-7");
        assertThat(watermarkPuts).as("重投不经过读库那一步，水位不推进").isEmpty();
        assertThat(lastJobUpdate().getParamNameValuePairs().values())
                .as("任务上的「最近运行」被这次重投写成 SUCCESS").contains("SUCCESS");
    }

    // ---------- 案例三：再跑一次仍整批重发 ----------

    @Test
    void nextFullRunResendsTheWholeBatchBecauseWatermarkNeverMoved() throws Exception {
        startRoutes(chain());
        assertThatThrownBy(() -> trigger()).isInstanceOf(Exception.class);
        MessageStep failed = failedCallStep();

        failOrder.set(null);
        restubUpstream(failed.getRunId(), failed.getMessageId());
        history.redeliver(failed.getId());
        assertThat(watermarkPuts).as("重投之后水位还在原处").isEmpty();

        trigger(); // 再跑一次（= 重跑任务 / 下一轮定时）

        assertThat(httpCalls.get()).as("首跑 8 条 + 重投 1 条 + 再跑 8 条").isEqualTo(ROWS + 1 + ROWS);
        assertThat(runs).as("三次运行：首跑 FAILED、重投 SUCCESS、再跑 SUCCESS").hasSize(3);
        assertThat(runNumber(3).getStatus()).isEqualTo("SUCCESS");
        assertThat(watermarkPuts).as("整批完整跑通后才推进，且只推一次").containsExactly(8L);
    }

    // ---------- 脚手架 ----------

    private List<Action> chain() {
        return List.of(
                action(STEP_READ, ActionKind.READ_SQL, Map.of("dataSourceId", DB_DS,
                        "sql", "select id, order_no from po_order where {watermark}",
                        "watermarkType", "SEQUENCE", "watermarkColumn", "id", "businessKey", "order_no")),
                action(STEP_MAP, ActionKind.FIELD_MAP, Map.of("rules", List.of(
                        Map.of("sourceStep", STEP_READ, "source", "order_no", "target", "order_no")))),
                action(STEP_MAP_AGAIN, ActionKind.FIELD_MAP, Map.of("rules", List.of(
                        Map.of("sourceStep", STEP_MAP, "source", "order_no", "target", "order_no")))),
                action(STEP_CALL, ActionKind.HTTP_CALL, Map.of("dataSourceId", HTTP_DS,
                        "path", "/register", "method", "POST")),
                action(STEP_WRITE, ActionKind.WRITE_UPSERT, Map.of("dataSourceId", DB_DS,
                        "tableName", "po_receipt", "idempotencyKey", "order_no")));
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

    private MessageStep failedCallStep() {
        return stepsAt(runNumber(1).getId(), STEP_CALL).stream()
                .filter(s -> "FAILED".equals(s.getStatus()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("首跑应当有一条 FAILED 的第 4 步"));
    }

    /** 重投会读「同一条消息更早的 SUCCESS 步」当上游上下文：把 mock 收窄到那条消息自己的步骤。 */
    private void restubUpstream(Long runId, String messageId) {
        when(messageStepMapper.selectList(any())).thenAnswer(inv -> steps.values().stream()
                .filter(s -> runId.equals(s.getRunId()) && messageId.equals(s.getMessageId()))
                .toList());
    }

    private LambdaUpdateWrapper<Job> lastJobUpdate() {
        assertThat(jobUpdates).as("运行结束要回写任务上的最近运行结果").isNotEmpty();
        return jobUpdates.getLast();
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

    private String queryString(String sql) {
        List<String> rows = customerJdbc.queryForList(sql, String.class);
        return rows.isEmpty() ? null : rows.getFirst();
    }
}
