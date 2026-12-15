package org.fluxgate.studio.admin.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.client.DistinctIterable;
import com.mongodb.client.FindIterable;
import com.mongodb.client.ListIndexesIterable;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.result.UpdateResult;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.fluxgate.adapter.mongo.converter.RateLimitRuleConverter;
import org.fluxgate.adapter.mongo.converter.RateLimitRuleMongoConverter;
import org.fluxgate.core.config.LimitScope;
import org.fluxgate.core.config.OnLimitExceedPolicy;
import org.fluxgate.core.config.QuotaPeriod;
import org.fluxgate.core.config.RateLimitAlgorithm;
import org.fluxgate.core.config.RateLimitBand;
import org.fluxgate.core.config.RateLimitRule;
import org.fluxgate.core.spi.RateLimitRuleRepository;
import org.fluxgate.studio.admin.dto.request.RateBandRequest;
import org.fluxgate.studio.admin.dto.request.UpdateRuleRequest;
import org.fluxgate.studio.admin.dto.response.RuleResponse;
import org.fluxgate.studio.admin.exception.InvalidRuleException;
import org.fluxgate.studio.admin.service.RuleService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class MongoStudioRuleRepositoryTest {

  private MongoCollection<Document> collection;
  private MongoStudioRuleRepository repository;

  @BeforeEach
  @SuppressWarnings("unchecked")
  void setUp() {
    collection = mock(MongoCollection.class);
    ListIndexesIterable<Document> indexes = mock(ListIndexesIterable.class);
    MongoCursor<Document> cursor = mock(MongoCursor.class);
    when(collection.listIndexes()).thenReturn(indexes);
    when(indexes.iterator()).thenReturn(cursor);
    repository = new MongoStudioRuleRepository(collection);
  }

  private static Document ruleDocument(String id, boolean enabled, Long version) {
    Document document =
        new Document()
            .append("id", id)
            .append("name", "Rule " + id)
            .append("enabled", enabled)
            .append("scope", "PER_IP")
            .append("keyStrategyId", "ip")
            .append("onLimitExceedPolicy", "REJECT_REQUEST")
            .append("ruleSetId", "set-1")
            .append(
                "bands",
                List.of(
                    new Document()
                        .append("windowSeconds", 60L)
                        .append("capacity", 100L)
                        .append("label", "per-minute")));
    if (version != null) {
      document.append("attributes", new Document("version", version));
    }
    return document;
  }

  private static RateLimitRule rule(String id, long version) {
    return RateLimitRule.builder(id)
        .name("Rule " + id)
        .enabled(true)
        .scope(LimitScope.PER_IP)
        .keyStrategyId("ip")
        .onLimitExceedPolicy(OnLimitExceedPolicy.REJECT_REQUEST)
        .ruleSetId("set-1")
        .attributes(Map.of(RuleVersions.VERSION_ATTRIBUTE, version))
        .addBand(RateLimitBand.builder(Duration.ofSeconds(60), 100).label("per-minute").build())
        .build();
  }

  @SuppressWarnings("unchecked")
  private FindIterable<Document> stubFind(List<Document> documents) {
    FindIterable<Document> iterable = mock(FindIterable.class);
    when(collection.find(any(Bson.class))).thenReturn(iterable);
    when(iterable.first()).thenReturn(documents.isEmpty() ? null : documents.getFirst());
    when(iterable.sort(any(Bson.class))).thenReturn(iterable);
    when(iterable.skip(anyInt())).thenReturn(iterable);
    when(iterable.limit(anyInt())).thenReturn(iterable);
    when(iterable.into(any(Collection.class)))
        .thenAnswer(
            invocation -> {
              Collection<Document> target = invocation.getArgument(0);
              target.addAll(documents);
              return target;
            });
    return iterable;
  }

  @SuppressWarnings("unchecked")
  private void stubDistinct(String... ruleSetIds) {
    DistinctIterable<String> iterable = mock(DistinctIterable.class);
    when(collection.distinct("ruleSetId", String.class)).thenReturn(iterable);
    when(iterable.into(any(Collection.class)))
        .thenAnswer(
            invocation -> {
              Collection<String> target = invocation.getArgument(0);
              target.addAll(Arrays.asList(ruleSetIds));
              return target;
            });
  }

  @Test
  void explicitEmptyTagsClearStoredTagsWhilePreservingExtensions() {
    assertTagsUpdate(List.of(), List.of());
  }

  @ParameterizedTest
  @ValueSource(strings = {"{}", "{\"tags\":null}"})
  void omittedOrNullTagsPreserveStoredTagsAndExtensions(String json) throws Exception {
    UpdateRuleRequest decoded = new ObjectMapper().readValue(json, UpdateRuleRequest.class);
    assertTagsUpdate(decoded.tags(), List.of("existing"));
  }

  @Test
  void explicitTagsReplaceStoredTagsWhilePreservingExtensions() {
    assertTagsUpdate(List.of("replacement"), List.of("replacement"));
  }

  private void assertTagsUpdate(List<String> submittedTags, List<String> expectedTags) {
    Document stored = ruleDocument("rule-tags", true, 1L);
    stored
        .get("attributes", Document.class)
        .append("tags", List.of("existing"))
        .append("vendor", new Document("nested", "preserve"));
    stubFind(List.of(stored));
    when(collection.replaceOne(any(Bson.class), any(Document.class)))
        .thenReturn(UpdateResult.acknowledged(1, 1L, null));
    RuleService service = new RuleService(mock(RateLimitRuleRepository.class), repository);
    service.updateRule(
        "set-1",
        "rule-tags",
        new UpdateRuleRequest(
            "Edited",
            true,
            "PER_IP",
            "ip",
            "REJECT_REQUEST",
            List.of(new RateBandRequest(60L, 100L, "per-minute")),
            "set-1",
            submittedTags,
            null,
            1L),
        null);
    ArgumentCaptor<Document> replacement = ArgumentCaptor.forClass(Document.class);
    verify(collection).replaceOne(any(Bson.class), replacement.capture());
    Document attributes = replacement.getValue().get("attributes", Document.class);
    assertThat(attributes.getList("tags", String.class)).isEqualTo(expectedTags);
    assertThat(attributes.get("vendor")).isEqualTo(new Document("nested", "preserve"));
    assertThat(attributes.getLong("version")).isEqualTo(2L);
  }

  @Test
  @DisplayName("should page with skip and limit")
  void shouldPageWithSkipAndLimit() {
    // given
    FindIterable<Document> iterable = stubFind(List.of(ruleDocument("rule-1", true, 2L)));

    // when
    List<RateLimitRule> rules = repository.findPage(null, 40, 20);

    // then
    assertThat(rules).hasSize(1);
    assertThat(rules.get(0).getId()).isEqualTo("rule-1");
    assertThat(RuleVersions.versionOf(rules.get(0))).isEqualTo(2L);
    verify(iterable).skip(40);
    verify(iterable).limit(20);
  }

  @Test
  @DisplayName("should filter the page by rule set")
  void shouldFilterPageByRuleSet() {
    // given
    stubFind(List.of());

    // when
    repository.findPage("set-1", 0, 10);

    // then
    ArgumentCaptor<Bson> filter = ArgumentCaptor.forClass(Bson.class);
    verify(collection).find(filter.capture());
    assertThat(filter.getValue().toString()).contains("set-1");
  }

  @Test
  @DisplayName("should count with countDocuments")
  void shouldCountWithCountDocuments() {
    // given
    when(collection.countDocuments(any(Bson.class))).thenReturn(7L);

    // when/then
    assertThat(repository.count(null)).isEqualTo(7L);
    assertThat(repository.count("  ")).isEqualTo(7L);
    assertThat(repository.count("set-1")).isEqualTo(7L);
  }

  @Test
  @DisplayName("should compute statistics without loading the rules")
  void shouldComputeStatistics() {
    // given
    when(collection.countDocuments(any(Bson.class))).thenReturn(10L, 6L);
    stubDistinct("set-a", "set-b", null, "", "set-a");

    // when
    RuleStatistics statistics = repository.statistics();

    // then
    assertThat(statistics.totalRules()).isEqualTo(10L);
    assertThat(statistics.activeRules()).isEqualTo(6L);
    assertThat(statistics.disabledRules()).isEqualTo(4L);
    assertThat(statistics.totalRuleSets()).isEqualTo(2L);
  }

  @Test
  @DisplayName("should replace the rule when the stored version matches")
  void shouldReplaceWhenVersionMatches() {
    // given
    stubFind(List.of(ruleDocument("rule-1", true, 2L)));
    UpdateResult result = mock(UpdateResult.class);
    when(result.getMatchedCount()).thenReturn(1L);
    when(collection.replaceOne(any(Bson.class), any(Document.class))).thenReturn(result);

    // when
    boolean replaced = repository.replaceIfVersionMatches(rule("rule-1", 3L), 2L);

    // then
    assertThat(replaced).isTrue();
    ArgumentCaptor<Bson> filter = ArgumentCaptor.forClass(Bson.class);
    verify(collection).replaceOne(filter.capture(), any(Document.class));
    assertThat(filter.getValue().toString()).contains("$expr").contains("$literal");
  }

  @Test
  @DisplayName("should report a mismatch when nothing was replaced")
  void shouldReportMismatch() {
    // given
    stubFind(List.of(ruleDocument("rule-1", true, 2L)));
    UpdateResult result = mock(UpdateResult.class);
    when(result.getMatchedCount()).thenReturn(0L);
    when(collection.replaceOne(any(Bson.class), any(Document.class))).thenReturn(result);

    // when/then
    assertThat(repository.replaceIfVersionMatches(rule("rule-1", 3L), 2L)).isFalse();
  }

  @Test
  @DisplayName("should adopt rules written before versioning was introduced")
  void shouldAdoptUnversionedRules() {
    // given
    stubFind(List.of(ruleDocument("rule-1", true, null)));
    UpdateResult hit = mock(UpdateResult.class);
    when(hit.getMatchedCount()).thenReturn(1L);
    when(collection.replaceOne(any(Bson.class), any(Document.class))).thenReturn(hit);

    // when
    boolean replaced =
        repository.replaceIfVersionMatches(rule("rule-1", 1L), RuleVersions.INITIAL_VERSION);

    // then
    assertThat(replaced).isTrue();
  }

  /** A stored rule written by the core converter, which always records each band algorithm. */
  private static Document coreWritten(RateLimitBand... bands) {
    RateLimitRule.Builder builder =
        RateLimitRule.builder("rule-bands")
            .name("Bands")
            .enabled(true)
            .scope(LimitScope.PER_IP)
            .keyStrategyId("ip")
            .onLimitExceedPolicy(OnLimitExceedPolicy.REJECT_REQUEST)
            .ruleSetId("set-1")
            .attributes(Map.of(RuleVersions.VERSION_ATTRIBUTE, 1L));
    for (RateLimitBand band : bands) {
      builder.addBand(band);
    }
    return RateLimitRuleMongoConverter.toBson(RateLimitRuleConverter.toDocument(builder.build()));
  }

  private static RateLimitBand band(long windowSeconds, long capacity, String label) {
    return RateLimitBand.builder(Duration.ofSeconds(windowSeconds), capacity).label(label).build();
  }

  private record Edit(RuleResponse response, List<Document> bands) {}

  private Edit edit(Document stored, RateBandRequest... bands) {
    stubFind(List.of(stored));
    when(collection.replaceOne(any(Bson.class), any(Document.class)))
        .thenReturn(UpdateResult.acknowledged(1, 1L, null));
    RuleService service = new RuleService(mock(RateLimitRuleRepository.class), repository);
    RuleResponse response =
        service.updateRule(
            stored.getString("ruleSetId"),
            stored.getString("id"),
            new UpdateRuleRequest(
                "Edited",
                true,
                "PER_IP",
                "ip",
                "REJECT_REQUEST",
                List.of(bands),
                null,
                null,
                null,
                RuleVersions.versionOf(stored.get("attributes", Map.class))),
            null);
    ArgumentCaptor<Document> replacement = ArgumentCaptor.forClass(Document.class);
    verify(collection).replaceOne(any(Bson.class), replacement.capture());
    return new Edit(response, replacement.getValue().getList("bands", Document.class));
  }

  @Test
  @DisplayName("should remove a band of a rule that Studio created")
  void removesBandOfStudioCreatedRule() {
    Document stored = coreWritten(band(60, 30, ""), band(600, 100, ""));

    Edit edit = edit(stored, new RateBandRequest(60L, 30L, ""));

    assertThat(edit.bands()).extracting(b -> b.get("windowSeconds")).containsExactly(60L);
  }

  @Test
  @DisplayName("should change the window of an unlabelled band of a rule that Studio created")
  void changesUnlabelledWindowOfStudioCreatedRule() {
    Document stored = coreWritten(band(60, 30, ""), band(600, 100, ""));

    Edit edit =
        edit(stored, new RateBandRequest(120L, 30L, ""), new RateBandRequest(600L, 100L, ""));

    assertThat(edit.bands()).extracting(b -> b.get("windowSeconds")).containsExactly(120L, 600L);
  }

  @Test
  @DisplayName("should rename a band label of a rule that Studio created")
  void renamesLabelOfStudioCreatedRule() {
    Document stored = coreWritten(band(60, 30, "per-minute"));

    Edit edit = edit(stored, new RateBandRequest(60L, 30L, "per-min"));

    assertThat(edit.bands()).extracting(b -> b.getString("label")).containsExactly("per-min");
  }

  @Test
  @DisplayName("should switch the algorithm of an existing band and report it")
  void switchesAlgorithmOfExistingBand() {
    Document stored = coreWritten(band(60, 30, "per-minute"));

    Edit edit = edit(stored, new RateBandRequest(60L, 30L, "per-minute", "SLIDING_WINDOW"));

    assertThat(edit.bands().getFirst().getString("algorithm")).isEqualTo("SLIDING_WINDOW");
    assertThat(edit.response().bands().getFirst().algorithm()).isEqualTo("SLIDING_WINDOW");
  }

  @Test
  @DisplayName("should keep the stored algorithm and its settings when the request omits it")
  void keepsStoredAlgorithmWhenOmitted() {
    Document stored =
        coreWritten(
            RateLimitBand.builder(Duration.ofSeconds(60), 30)
                .label("per-minute")
                .algorithm(RateLimitAlgorithm.SLIDING_WINDOW)
                .slidingWindowBuckets(6)
                .build());

    Edit edit = edit(stored, new RateBandRequest(60L, 40L, "per-minute"));

    Document merged = edit.bands().getFirst();
    assertThat(merged.getString("algorithm")).isEqualTo("SLIDING_WINDOW");
    assertThat(merged.getInteger("slidingWindowBuckets")).isEqualTo(6);
    assertThat(merged.get("capacity")).isEqualTo(40L);
    assertThat(edit.response().bands().getFirst().algorithm()).isEqualTo("SLIDING_WINDOW");
  }

  @Test
  @DisplayName("should keep a calendar quota band on the fixed window and report its period")
  void keepsCalendarQuotaBand() {
    Document stored =
        coreWritten(
            RateLimitBand.builder(Duration.ofDays(1), 1000)
                .label("daily")
                .algorithm(RateLimitAlgorithm.FIXED_WINDOW)
                .quotaPeriod(QuotaPeriod.DAILY)
                .build());

    Edit edit = edit(stored, new RateBandRequest(86400L, 2000L, "daily"));

    assertThat(edit.bands().getFirst().getString("quotaPeriod")).isEqualTo("DAILY");
    assertThat(edit.response().bands().getFirst().algorithm()).isEqualTo("FIXED_WINDOW");
    assertThat(edit.response().bands().getFirst().quotaPeriod()).isEqualTo("DAILY");
  }

  @Test
  @DisplayName("should reject moving a calendar quota band off the fixed window without writing")
  void rejectsCalendarQuotaBandAlgorithmChange() {
    Document stored =
        coreWritten(
            RateLimitBand.builder(Duration.ofDays(1), 1000)
                .label("daily")
                .algorithm(RateLimitAlgorithm.FIXED_WINDOW)
                .quotaPeriod(QuotaPeriod.DAILY)
                .build());

    assertThatThrownBy(
            () -> edit(stored, new RateBandRequest(86400L, 1000L, "daily", "TOKEN_BUCKET")))
        .isInstanceOf(InvalidRuleException.class)
        .hasMessageContaining("calendar quota");
    verify(collection, never()).replaceOne(any(Bson.class), any(Document.class));
  }

  @Test
  @DisplayName("should refuse a merged band that the engine could not load")
  void refusesMergeTheEngineCannotLoad() {
    Document stored =
        coreWritten(
            RateLimitBand.builder(Duration.ofSeconds(60), 30)
                .label("per-minute")
                .slidingWindowBuckets(1)
                .build());

    assertThatThrownBy(
            () -> edit(stored, new RateBandRequest(60L, 30L, "per-minute", "SLIDING_WINDOW")))
        .isInstanceOf(InvalidRuleException.class)
        .hasMessageContaining("slidingWindowBuckets");
    verify(collection, never()).replaceOne(any(Bson.class), any(Document.class));
  }

  @Test
  @DisplayName("should leave a band without an algorithm key unchanged unless one is chosen")
  void leavesLegacyBandWithoutAlgorithmKey() {
    assertThat(
            edit(ruleDocument("rule-1", true, 1L), new RateBandRequest(60L, 50L, "per-minute"))
                .bands()
                .getFirst())
        .doesNotContainKey("algorithm");
  }

  @Test
  @DisplayName("should write an explicitly chosen algorithm to a band without an algorithm key")
  void writesChosenAlgorithmToLegacyBand() {
    Edit edit =
        edit(
            ruleDocument("rule-1", true, 1L),
            new RateBandRequest(60L, 100L, "per-minute", "FIXED_WINDOW"));

    assertThat(edit.bands().getFirst().getString("algorithm")).isEqualTo("FIXED_WINDOW");
  }

  private static RateLimitBand sliding(long windowSeconds, long capacity, String label) {
    return RateLimitBand.builder(Duration.ofSeconds(windowSeconds), capacity)
        .label(label)
        .algorithm(RateLimitAlgorithm.SLIDING_WINDOW)
        .build();
  }

  private static RateLimitBand daily() {
    return RateLimitBand.builder(Duration.ofDays(1), 1000)
        .label("daily")
        .algorithm(RateLimitAlgorithm.FIXED_WINDOW)
        .quotaPeriod(QuotaPeriod.DAILY)
        .build();
  }

  @Test
  @DisplayName("should refuse a rename without an algorithm that would reset a sliding window band")
  void refusesRenameThatWouldResetStoredAlgorithm() {
    Document stored = coreWritten(sliding(60, 30, "per-minute"));

    assertThatThrownBy(() -> edit(stored, new RateBandRequest(60L, 30L, "per-min")))
        .isInstanceOf(InvalidRuleException.class)
        .hasMessageContaining("per-minute")
        .hasMessageContaining("SLIDING_WINDOW")
        .hasMessageContaining("send the algorithm");
    verify(collection, never()).replaceOne(any(Bson.class), any(Document.class));
  }

  @Test
  @DisplayName("should refuse an unlabelled window change without an algorithm on a fixed window")
  void refusesUnlabelledWindowChangeThatWouldResetStoredAlgorithm() {
    Document stored =
        coreWritten(
            RateLimitBand.builder(Duration.ofSeconds(60), 30)
                .algorithm(RateLimitAlgorithm.FIXED_WINDOW)
                .build());

    assertThatThrownBy(() -> edit(stored, new RateBandRequest(120L, 30L, "")))
        .isInstanceOf(InvalidRuleException.class)
        .hasMessageContaining("FIXED_WINDOW");
    verify(collection, never()).replaceOne(any(Bson.class), any(Document.class));
  }

  @Test
  @DisplayName("should rename a sliding window band when the request sends its algorithm")
  void renamesBandWhenAlgorithmIsSent() {
    Document stored = coreWritten(sliding(60, 30, "per-minute"));

    Edit edit = edit(stored, new RateBandRequest(60L, 30L, "per-min", "SLIDING_WINDOW"));

    assertThat(edit.bands().getFirst())
        .containsEntry("label", "per-min")
        .containsEntry("algorithm", "SLIDING_WINDOW");
  }

  @Test
  @DisplayName("should remove a sliding window band when every remaining band is matched")
  void removesSlidingWindowBandWithoutAlgorithm() {
    Document stored = coreWritten(sliding(60, 30, "per-minute"), band(3600, 500, "per-hour"));

    Edit edit = edit(stored, new RateBandRequest(3600L, 600L, "per-hour"));

    assertThat(edit.bands()).extracting(b -> b.getString("label")).containsExactly("per-hour");
  }

  static Stream<Object> handWrittenMinute() {
    return Stream.of(60, 60.0);
  }

  @ParameterizedTest
  @MethodSource("handWrittenMinute")
  @DisplayName("should match an unlabelled band whose window is not stored as a 64 bit integer")
  void matchesHandWrittenWindowByValue(Object window) {
    Document stored = coreWritten(sliding(60, 30, null));
    Document band = stored.getList("bands", Document.class).getFirst();
    band.put("windowSeconds", window);
    band.remove("label");

    Edit edit = edit(stored, new RateBandRequest(60L, 45L, null));

    assertThat(edit.bands().getFirst())
        .doesNotContainKey("label")
        .containsEntry("algorithm", "SLIDING_WINDOW")
        .containsEntry("capacity", 45L);
  }

  @Test
  @DisplayName("should edit a calendar band whose window is stored as a 32 bit integer")
  void editsCalendarBandWithInt32Window() {
    Document stored = coreWritten(daily());
    stored.getList("bands", Document.class).getFirst().put("windowSeconds", 86400);

    Edit edit = edit(stored, new RateBandRequest(86400L, 2000L, "daily"));

    assertThat(edit.bands().getFirst())
        .containsEntry("quotaPeriod", "DAILY")
        .containsEntry("capacity", 2000L);
  }

  @Test
  @DisplayName("should refuse a calendar band off the fixed window even without the rule service")
  void refusesCalendarBandOffFixedWindowWithoutRuleService() {
    stubFind(List.of(coreWritten(daily())));
    RateLimitRule edited =
        RateLimitRule.builder("rule-bands")
            .name("Bands")
            .enabled(true)
            .scope(LimitScope.PER_IP)
            .keyStrategyId("ip")
            .onLimitExceedPolicy(OnLimitExceedPolicy.REJECT_REQUEST)
            .ruleSetId("set-1")
            .attributes(Map.of(RuleVersions.VERSION_ATTRIBUTE, 2L))
            .addBand(band(86400, 1000, "daily"))
            .build();

    assertThatThrownBy(() -> repository.replaceIfVersionMatches(edited, 1L))
        .isInstanceOf(InvalidRuleException.class)
        .hasMessageContaining("FIXED_WINDOW");
    verify(collection, never()).replaceOne(any(Bson.class), any(Document.class));
  }

  @Test
  @DisplayName("should refuse a calendar quota band rename with the same message as the fallback")
  void refusesCalendarBandRenameWithItsAlgorithm() {
    Document stored = coreWritten(daily());

    assertThatThrownBy(
            () -> edit(stored, new RateBandRequest(86400L, 1000L, "day", "FIXED_WINDOW")))
        .isInstanceOf(InvalidRuleException.class)
        .hasMessageContaining("cannot remove or rename the calendar quota band daily");
    verify(collection, never()).replaceOne(any(Bson.class), any(Document.class));
  }
}
