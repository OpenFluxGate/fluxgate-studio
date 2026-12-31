package org.fluxgate.studio.admin.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.bson.Document;
import org.fluxgate.adapter.mongo.repository.MongoRateLimitRuleRepository;
import org.fluxgate.core.config.RateLimitAlgorithm;
import org.fluxgate.core.config.RateLimitBand;
import org.fluxgate.core.exception.InvalidRuleConfigException;
import org.fluxgate.studio.admin.dto.request.CreateRuleRequest;
import org.fluxgate.studio.admin.dto.request.RateBandRequest;
import org.fluxgate.studio.admin.dto.request.UpdateRuleRequest;
import org.fluxgate.studio.admin.dto.response.RateBandResponse;
import org.fluxgate.studio.admin.dto.response.RuleProblem;
import org.fluxgate.studio.admin.dto.response.RuleResponse;
import org.fluxgate.studio.admin.exception.InvalidRuleException;
import org.fluxgate.studio.admin.service.RuleService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Rules with several limits that have no name, from the request to the reader of the services. */
@Testcontainers
class SharedPlaceholderTest {

  private static final String SET = "login-api";

  @Container static final MongoDBContainer MONGO = new MongoDBContainer("mongo:7.0");

  private MongoClient client;
  private MongoCollection<Document> collection;
  private MongoRateLimitRuleRepository services;
  private RuleService studio;

  @BeforeEach
  void setUp() {
    client = MongoClients.create(MONGO.getReplicaSetUrl());
    collection = client.getDatabase("shared_placeholder").getCollection("rules");
    collection.drop();
    services = new MongoRateLimitRuleRepository(collection);
    studio = new RuleService(services, new MongoStudioRuleRepository(collection));
  }

  @AfterEach
  void close() {
    client.close();
  }

  private static List<RateBandRequest> bands(String label) {
    return List.of(new RateBandRequest(60L, 10L, label), new RateBandRequest(3600L, 100L, label));
  }

  private static CreateRuleRequest create(String id, String label) {
    return new CreateRuleRequest(
        id, id, true, "PER_IP", "ip", "REJECT_REQUEST", bands(label), SET, null, null);
  }

  private static UpdateRuleRequest update(String label) {
    return updateWith(bands(label).toArray(RateBandRequest[]::new));
  }

  private static UpdateRuleRequest updateWith(RateBandRequest... bands) {
    return new UpdateRuleRequest(
        "broken", true, "PER_IP", "ip", "REJECT_REQUEST", List.of(bands), SET, null, null, 1L);
  }

  /** The form that Studio 0.7.0 and older stored for two limits without a name. */
  private void storeSharedPlaceholder() {
    studio.createRule(create("broken", ""));
    collection.updateOne(
        Filters.eq("id", "broken"),
        new Document("$set", new Document("bands.$[].label", "default").append("vendor", "keep")));
  }

  private List<String> storedLabels(String id) {
    return collection.find(Filters.eq("id", id)).first().getList("bands", Document.class).stream()
        .map(band -> band.getString("label"))
        .toList();
  }

  @Test
  void limitsSentWithoutNamesLoadInServices() {
    studio.createRule(create("unnamed", null));

    assertThat(storedLabels("unnamed")).containsExactly("", "");
    assertThat(services.findByRuleSetId(SET).getFirst().getBands())
        .extracting(RateLimitBand::getKeyLabel)
        .containsExactly("10-per-60s", "100-per-3600s");
  }

  @Test
  void limitAddedWithoutANameLeavesTheStoredPlaceholderAlone() {
    studio.createRule(create("grows", ""));
    collection.updateOne(
        Filters.eq("id", "grows"),
        new Document(
            "$set",
            new Document(
                "bands",
                List.of(
                    new Document("windowSeconds", 60L)
                        .append("capacity", 10L)
                        .append("label", "default")))));

    studio.updateRule(SET, "grows", update(null), null);

    assertThat(storedLabels("grows")).containsExactly("default", "");
    assertThat(services.findByRuleSetId(SET)).hasSize(1);
  }

  @Test
  void ruleThatServicesCannotLoadStaysVisible() {
    storeSharedPlaceholder();
    studio.createRule(create("good", "")); // stands in the same rule set
    assertThatThrownBy(() -> services.findByRuleSetId(SET))
        .isInstanceOf(InvalidRuleConfigException.class)
        .hasMessageContaining("Duplicate band key label 'default'");

    List<RuleResponse> rules = studio.getRulesByRuleSetId(SET);

    assertThat(rules).extracting(RuleResponse::id).containsExactly("broken", "good");
    RuleResponse broken = rules.getFirst();
    assertThat(broken.problems()).containsExactly(RuleProblem.UNNAMED_LIMITS);
    assertThat(broken.bands()).extracting(RateBandResponse::label).containsExactly("", "");
    assertThat(broken.attributes()).isEmpty();
    assertThat(rules.getLast().problems()).isEmpty();
  }

  static Stream<Arguments> saves() {
    return Stream.of(
        Arguments.of(
            "switch", (Consumer<RuleService>) studio -> studio.toggleRule(SET, "broken", null)),
        Arguments.of(
            "save without names",
            (Consumer<RuleService>) studio -> studio.updateRule(SET, "broken", update(null), null)),
        Arguments.of(
            "save from the console",
            (Consumer<RuleService>) studio -> studio.updateRule(SET, "broken", update(""), null)),
        Arguments.of(
            "import",
            (Consumer<RuleService>) studio -> studio.importRules(List.of(create("broken", null)))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("saves")
  void everySaveCorrectsTheRule(String name, Consumer<RuleService> save) {
    storeSharedPlaceholder();

    save.accept(studio);

    assertThat(storedLabels("broken")).containsExactly("", "");
    assertThat(services.findByRuleSetId(SET)).hasSize(1);
    RuleResponse corrected = studio.getRuleById(SET, "broken");
    assertThat(corrected.problems()).isEmpty();
    assertThat(corrected.version()).isEqualTo(2L);
    Document stored = collection.find(Filters.eq("id", "broken")).first();
    assertThat(stored.getString("vendor")).isEqualTo("keep");
    assertThat(stored.get("attributes", Document.class).keySet()).containsExactly("version");
  }

  static Stream<Arguments> savesWithoutAnotherLimit() {
    return Stream.of(
        Arguments.of(
            "switch", (Consumer<RuleService>) studio -> studio.toggleRule(SET, "broken", null)),
        Arguments.of(
            "save again",
            (Consumer<RuleService>)
                studio ->
                    studio.updateRule(
                        SET,
                        "broken",
                        updateWith(
                            new RateBandRequest(60L, 10L, "", "TOKEN_BUCKET"),
                            new RateBandRequest(60L, 100L, "", "FIXED_WINDOW")),
                        null)));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("savesWithoutAnotherLimit")
  void unnamedLimitsWithTheSameWindowAreCorrectedToo(String name, Consumer<RuleService> save) {
    storeSharedPlaceholder();
    Document first =
        new Document("windowSeconds", 60L).append("capacity", 10L).append("vendor", "first");
    Document second =
        new Document("windowSeconds", 60L)
            .append("capacity", 100L)
            .append("algorithm", "FIXED_WINDOW")
            .append("vendor", "second");
    collection.updateOne(
        Filters.eq("id", "broken"),
        new Document(
            "$set",
            new Document(
                "bands",
                List.of(
                    new Document(first).append("label", "default"),
                    new Document(second).append("label", "default")))));

    save.accept(studio);

    assertThat(collection.find().first().getList("bands", Document.class))
        .extracting(band -> band.getString("vendor"), band -> band.getString("label"))
        .containsExactly(tuple("first", ""), tuple("second", ""));
    assertThat(services.findByRuleSetId(SET).getFirst().getBands())
        .extracting(RateLimitBand::getCapacity, RateLimitBand::getAlgorithm)
        .containsExactly(
            tuple(10L, RateLimitAlgorithm.TOKEN_BUCKET),
            tuple(100L, RateLimitAlgorithm.FIXED_WINDOW));
  }

  @Test
  void changeOfOneOfTwoUnnamedLimitsWithTheSameWindowIsRefused() {
    storeSharedPlaceholder();
    collection.updateOne(
        Filters.eq("id", "broken"),
        new Document("$set", new Document("bands.$[].windowSeconds", 60L)));

    assertThatThrownBy(
            () ->
                studio.updateRule(
                    SET,
                    "broken",
                    updateWith(
                        new RateBandRequest(60L, 10L, ""), new RateBandRequest(60L, 99L, "")),
                    null))
        .isInstanceOf(InvalidRuleException.class)
        .hasMessageContaining("ambiguous band identity");
  }

  @Test
  void exchangedLimitsKeepTheirOwnStoredFields() {
    studio.createRule(create("swapped", ""));
    collection.updateOne(
        Filters.eq("id", "swapped"),
        new Document(
            "$set",
            new Document("bands.0.vendor", "minute")
                .append("bands.1.vendor", "hour")
                .append("bands.1.algorithm", "FIXED_WINDOW")));

    studio.updateRule(
        SET,
        "swapped",
        updateWith(new RateBandRequest(3600L, 10L, ""), new RateBandRequest(60L, 100L, "")),
        null);

    assertThat(collection.find().first().getList("bands", Document.class))
        .extracting(band -> band.get("vendor"), band -> band.get("algorithm"))
        .containsExactly(tuple("hour", "FIXED_WINDOW"), tuple("minute", "TOKEN_BUCKET"));
  }

  @Test
  void nameDefaultIsStoredWhenItIsTyped() {
    studio.createRule(create("named", ""));

    RuleResponse answer =
        studio.updateRule(
            SET,
            "named",
            updateWith(
                new RateBandRequest(60L, 10L, "default"), new RateBandRequest(3600L, 100L, "")),
            null);

    assertThat(answer.bands()).extracting(RateBandResponse::label).containsExactly("default", "");
    assertThat(storedLabels("named")).containsExactly("default", "");
  }

  @Test
  void limitStoredWithoutTheFieldStaysWithoutIt() {
    studio.createRule(create("absent", ""));
    collection.updateOne(
        Filters.eq("id", "absent"), new Document("$unset", new Document("bands.$[].label", "")));

    studio.toggleRule(SET, "absent", null);

    assertThat(collection.find().first().getList("bands", Document.class))
        .noneMatch(band -> band.containsKey("label"));
  }

  @Test
  void switchAnswersWithoutTheProblemItCorrected() {
    storeSharedPlaceholder();

    assertThat(studio.toggleRule(SET, "broken", null).problems()).isEmpty();
  }

  @Test
  void ruleThatServicesCannotLoadCanBeDeleted() {
    storeSharedPlaceholder();

    studio.deleteRule(SET, "broken");

    assertThat(collection.countDocuments()).isZero();
  }
}
