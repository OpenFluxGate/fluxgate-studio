package org.fluxgate.studio.admin.service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.fluxgate.adapter.mongo.spi.RuleSetAccessControlSource;
import org.fluxgate.control.aop.NotifyFullReload;
import org.fluxgate.control.aop.NotifyRuleChange;
import org.fluxgate.core.config.LimitScope;
import org.fluxgate.core.config.OnLimitExceedPolicy;
import org.fluxgate.core.config.RateLimitAlgorithm;
import org.fluxgate.core.config.RateLimitBand;
import org.fluxgate.core.config.RateLimitRule;
import org.fluxgate.core.exception.InvalidRuleConfigException;
import org.fluxgate.core.spi.RateLimitRuleRepository;
import org.fluxgate.studio.admin.dto.request.CreateRuleRequest;
import org.fluxgate.studio.admin.dto.request.RateBandRequest;
import org.fluxgate.studio.admin.dto.request.SimulateRequest;
import org.fluxgate.studio.admin.dto.request.UpdateRuleRequest;
import org.fluxgate.studio.admin.dto.response.BandSimulationResponse;
import org.fluxgate.studio.admin.dto.response.ImportResultResponse;
import org.fluxgate.studio.admin.dto.response.PageResponse;
import org.fluxgate.studio.admin.dto.response.RateBandResponse;
import org.fluxgate.studio.admin.dto.response.RuleProblem;
import org.fluxgate.studio.admin.dto.response.RuleResponse;
import org.fluxgate.studio.admin.dto.response.SimulationResponse;
import org.fluxgate.studio.admin.exception.AmbiguousRuleException;
import org.fluxgate.studio.admin.exception.InvalidRuleException;
import org.fluxgate.studio.admin.exception.RuleAlreadyExistsException;
import org.fluxgate.studio.admin.exception.RuleNotFoundException;
import org.fluxgate.studio.admin.exception.RuleVersionMismatchException;
import org.fluxgate.studio.admin.exception.StorageOperationException;
import org.fluxgate.studio.admin.repository.BandIdentity;
import org.fluxgate.studio.admin.repository.RuleVersions;
import org.fluxgate.studio.admin.repository.SharedPlaceholder;
import org.fluxgate.studio.admin.repository.StudioRuleRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Service for managing rate limit rules. */
@Service
public class RuleService {

  /** Default page size applied when only one of the paging parameters is supplied. */
  public static final int DEFAULT_PAGE_SIZE = 50;

  /** Hard upper bound for the page size, protecting the storage engine from unbounded reads. */
  public static final int MAX_PAGE_SIZE = 200;

  private static final Logger log = LoggerFactory.getLogger(RuleService.class);

  private final RateLimitRuleRepository ruleRepository;
  private final StudioRuleRepository studioRuleRepository;
  private final boolean checkRedisLimits;

  public RuleService(
      RateLimitRuleRepository ruleRepository, StudioRuleRepository studioRuleRepository) {
    this(ruleRepository, studioRuleRepository, true);
  }

  @Autowired
  public RuleService(
      RateLimitRuleRepository ruleRepository,
      StudioRuleRepository studioRuleRepository,
      @Value("${fluxgate.studio.rules.check-redis-limits:true}") boolean checkRedisLimits) {
    this.ruleRepository = ruleRepository;
    this.studioRuleRepository = studioRuleRepository;
    this.checkRedisLimits = checkRedisLimits;
  }

  /**
   * Get all rules.
   *
   * @return list of all rules
   */
  public List<RuleResponse> getAllRules() {
    log.debug("Fetching all rules");
    try {
      return studioRuleRepository.findPage(null, 0, Integer.MAX_VALUE).stream()
          .map(this::toResponse)
          .toList();
    } catch (Exception e) {
      throw new StorageOperationException("findAll", e.getMessage(), e);
    }
  }

  /**
   * Get rules by rule set ID.
   *
   * @param ruleSetId the rule set ID
   * @return list of rules in the rule set
   */
  public List<RuleResponse> getRulesByRuleSetId(String ruleSetId) {
    log.debug("Fetching rules for ruleSetId: {}", ruleSetId);
    try {
      return studioRuleRepository.findPage(ruleSetId, 0, Integer.MAX_VALUE).stream()
          .map(this::toResponse)
          .toList();
    } catch (Exception e) {
      throw new StorageOperationException("findByRuleSetId", e.getMessage(), e);
    }
  }

  /**
   * Get a single page of rules, optionally filtered by rule set.
   *
   * @param ruleSetId optional rule set filter, {@code null} or blank for all rule sets
   * @param page zero based page index
   * @param size page size, at most {@value #MAX_PAGE_SIZE}
   * @return the requested page
   * @throws InvalidRuleException if the paging parameters are out of range
   */
  public PageResponse<RuleResponse> getRulesPage(String ruleSetId, int page, int size) {
    if (page < 0) {
      throw new InvalidRuleException("page", "must not be negative");
    }
    if (size < 1 || size > MAX_PAGE_SIZE) {
      throw new InvalidRuleException("size", "must be between 1 and " + MAX_PAGE_SIZE);
    }
    log.debug("Fetching rules page {} (size {}) for ruleSetId: {}", page, size, ruleSetId);
    try {
      List<RuleResponse> content =
          studioRuleRepository.findPage(ruleSetId, page * size, size).stream()
              .map(this::toResponse)
              .toList();
      long totalElements = studioRuleRepository.count(ruleSetId);
      return new PageResponse<>(content, page, size, totalElements);
    } catch (Exception e) {
      throw new StorageOperationException("findPage", e.getMessage(), e);
    }
  }

  /**
   * Get a rule by ID.
   *
   * @param id the rule ID
   * @return the rule
   * @throws RuleNotFoundException if rule not found
   */
  public RuleResponse getRuleById(String id) {
    log.debug("Fetching rule: {}", id);
    return toResponse(findRuleOrThrow(id, null, false));
  }

  public RuleResponse getRuleById(String ruleSetId, String id) {
    return toResponse(findRuleOrThrow(id, ruleSetId, true));
  }

  /**
   * Counts the keys on the deny list of a rule set, merged as the services merge them.
   *
   * @param ruleSetId the rule set ID
   * @return the number of denied keys, 0 when the rule storage has no such lists
   */
  public int countDeniedKeys(String ruleSetId) {
    if (!(ruleRepository instanceof RuleSetAccessControlSource lists)) {
      return 0;
    }
    try {
      return lists.findAccessControlByRuleSetId(ruleSetId).getDeniedKeys().size();
    } catch (Exception e) {
      throw new StorageOperationException("findAccessControl", e.getMessage(), e);
    }
  }

  /**
   * Create a new rule.
   *
   * @param request the create request
   * @return the created rule
   * @throws RuleAlreadyExistsException if rule already exists
   * @throws InvalidRuleException if the rule bands are not consistent
   */
  @NotifyRuleChange(ruleSetId = "#result.ruleSetId")
  public RuleResponse createRule(CreateRuleRequest request) {
    log.debug("Creating rule: {}", request.id());
    validateBands(request.bands());
    validateCreationSet(request.ruleSetId());
    try {
      if (studioRuleRepository
          .findById(studioRuleRepository.normalizeRuleSetId(request.ruleSetId()), request.id())
          .isPresent()) {
        throw new RuleAlreadyExistsException(request.id());
      }

      RateLimitRule rule = checked(() -> toEntity(request, RuleVersions.INITIAL_VERSION + 1, null));
      requireCountable(rule);
      if (!studioRuleRepository.insertIfAbsent(rule)) {
        throw new RuleAlreadyExistsException(request.id());
      }
      log.info("Rule created: {}", request.id());
      return toResponse(rule);
    } catch (RuleAlreadyExistsException | InvalidRuleException e) {
      throw e;
    } catch (Exception e) {
      throw new StorageOperationException("create", e.getMessage(), e);
    }
  }

  /**
   * Update an existing rule using optimistic locking.
   *
   * <p>The expected version comes from the request body or, when absent, from the {@code If-Match}
   * header. The write itself is a compare-and-set against the stored version, so a concurrent
   * update is rejected instead of silently overwritten.
   *
   * @param id the rule ID
   * @param request the update request
   * @param ifMatchVersion the version taken from the {@code If-Match} header, may be {@code null}
   * @return the updated rule
   * @throws RuleNotFoundException if rule not found
   * @throws InvalidRuleException if no version was supplied or the bands are inconsistent
   * @throws RuleVersionMismatchException if the rule was modified concurrently
   */
  @NotifyRuleChange(ruleSetId = "#result.ruleSetId")
  public RuleResponse updateRule(String id, UpdateRuleRequest request, Long ifMatchVersion) {
    return updateRuleInternal(id, request, ifMatchVersion, null, false);
  }

  @NotifyRuleChange(ruleSetId = "#result.ruleSetId")
  public RuleResponse updateRule(
      String ruleSetId, String id, UpdateRuleRequest request, Long ifMatchVersion) {
    return updateRuleInternal(id, request, ifMatchVersion, ruleSetId, true);
  }

  private RuleResponse updateRuleInternal(
      String id, UpdateRuleRequest request, Long ifMatchVersion, String ruleSetId, boolean scoped) {
    log.debug("Updating rule: {}", id);
    long expectedVersion = resolveExpectedVersion(request.version(), ifMatchVersion);
    RateLimitRule existing = findRuleOrThrow(id, ruleSetId, scoped);
    // Another writer can store two limits with one window. Such a rule can still be saved again.
    if (!holdsWindowsOf(existing, request.bands())) {
      validateBands(request.bands());
    }
    long currentVersion = RuleVersions.versionOf(existing);
    if (currentVersion != expectedVersion) {
      throw new RuleVersionMismatchException(id, expectedVersion, currentVersion);
    }

    if (request.ruleSetId() != null
        && !Objects.equals(request.ruleSetId(), existing.getRuleSetIdOrNull())) {
      throw new InvalidRuleException("ruleSetId", "cannot move a rule to another rule set");
    }
    RateLimitRule rule = checked(() -> toEntity(id, request, currentVersion + 1, existing));
    requireCountable(rule);
    if (!replaceOrThrow(rule, expectedVersion)) {
      // Lost the compare-and-set race: report the version that is stored now.
      throw new RuleVersionMismatchException(
          id,
          expectedVersion,
          RuleVersions.versionOf(findRuleOrThrow(id, existing.getRuleSetIdOrNull(), true)));
    }
    log.info("Rule updated: {} (version {} -> {})", id, currentVersion, currentVersion + 1);
    // The store keeps the attributes that a request leaves out, so the answer and the activity log
    // show them too.
    Map<String, Object> attributes = new HashMap<>(existing.getAttributes());
    attributes.putAll(rule.getAttributes());
    return toResponse(rule, attributes);
  }

  /**
   * Delete a rule by ID.
   *
   * @param id the rule ID
   * @return the rule set the rule belonged to, which is the one to announce
   * @throws RuleNotFoundException if rule not found
   */
  @NotifyRuleChange(ruleSetId = "#result")
  public String deleteRule(String id) {
    return deleteRuleInternal(id, null, false);
  }

  @NotifyRuleChange(ruleSetId = "#result")
  public String deleteRule(String ruleSetId, String id) {
    return deleteRuleInternal(id, ruleSetId, true);
  }

  private String deleteRuleInternal(String id, String ruleSetId, boolean scoped) {
    log.debug("Deleting rule: {}", id);
    try {
      RateLimitRule existing = findRuleOrThrow(id, ruleSetId, scoped);
      if (!studioRuleRepository.deleteById(existing.getRuleSetIdOrNull(), id)) {
        throw new RuleNotFoundException(id);
      }
      log.info("Rule deleted: {}", id);
      return existing.getRuleSetIdOrNull();
    } catch (RuleNotFoundException | AmbiguousRuleException e) {
      throw e;
    } catch (Exception e) {
      throw new StorageOperationException("delete", e.getMessage(), e);
    }
  }

  /**
   * Toggle rule enabled status.
   *
   * <p>Uses the same compare-and-set write as {@link #updateRule}: the version that was just read
   * is the expected version, so a concurrent edit is rejected with a version mismatch instead of
   * silently losing the change of the other writer. A caller who saw the rule earlier passes the
   * version of that time. Without it a rule that somebody else switched off meanwhile would go on
   * again.
   *
   * @param id the rule ID
   * @param ifMatchVersion the version that the caller saw, may be {@code null}
   * @return the updated rule
   * @throws RuleNotFoundException if rule not found
   * @throws RuleVersionMismatchException if the rule changed concurrently
   */
  @NotifyRuleChange(ruleSetId = "#result.ruleSetId")
  public RuleResponse toggleRule(String id, Long ifMatchVersion) {
    return toggleRuleInternal(id, null, false, ifMatchVersion);
  }

  @NotifyRuleChange(ruleSetId = "#result.ruleSetId")
  public RuleResponse toggleRule(String ruleSetId, String id, Long ifMatchVersion) {
    return toggleRuleInternal(id, ruleSetId, true, ifMatchVersion);
  }

  private RuleResponse toggleRuleInternal(
      String id, String ruleSetId, boolean scoped, Long ifMatchVersion) {
    log.debug("Toggling rule: {}", id);
    RateLimitRule rule = findRuleOrThrow(id, ruleSetId, scoped);
    long currentVersion = RuleVersions.versionOf(rule);
    if (ifMatchVersion != null && ifMatchVersion != currentVersion) {
      throw new RuleVersionMismatchException(id, ifMatchVersion, currentVersion);
    }

    Map<String, Object> attributes = new HashMap<>(rule.getAttributes());
    SharedPlaceholder.removeFrom(attributes);
    attributes.put(RuleVersions.VERSION_ATTRIBUTE, currentVersion + 1);

    RateLimitRule.Builder builder =
        RateLimitRule.builder(rule.getId())
            .name(rule.getName())
            .enabled(!rule.isEnabled())
            .scope(rule.getScope())
            .keyStrategyId(rule.getKeyStrategyId())
            .onLimitExceedPolicy(rule.getOnLimitExceedPolicy())
            .ruleSetId(rule.getRuleSetIdOrNull())
            .attributes(attributes);
    rule.getBands().forEach(builder::addBand);
    RateLimitRule toggled = builder.build();
    requireCountable(toggled);

    if (!replaceOrThrow(toggled, currentVersion)) {
      // Lost the compare-and-set race: report the version that is stored now.
      throw new RuleVersionMismatchException(
          id,
          currentVersion,
          RuleVersions.versionOf(findRuleOrThrow(id, rule.getRuleSetIdOrNull(), true)));
    }
    log.info(
        "Rule toggled: {} -> enabled={} (version {} -> {})",
        id,
        toggled.isEnabled(),
        currentVersion,
        currentVersion + 1);
    return toResponse(toggled);
  }

  /**
   * Delete all rules in a rule set.
   *
   * @param ruleSetId the rule set ID
   * @return number of deleted rules
   */
  @NotifyRuleChange(ruleSetId = "#ruleSetId")
  public int deleteByRuleSetId(String ruleSetId) {
    log.debug("Deleting rules for ruleSetId: {}", ruleSetId);
    try {
      int count = ruleRepository.deleteByRuleSetId(ruleSetId);
      log.info("Deleted {} rules for ruleSetId: {}", count, ruleSetId);
      return count;
    } catch (Exception e) {
      throw new StorageOperationException("deleteByRuleSetId", e.getMessage(), e);
    }
  }

  /**
   * Import a batch of rules, replacing rules that already exist.
   *
   * <p>A batch may span rule sets, so services are told to reload all of them. That also resets the
   * counters of rule sets the batch does not contain.
   *
   * @param requests the rules to import
   * @return a summary of created and updated rules
   * @throws InvalidRuleException if any rule carries duplicate or inconsistent bands
   */
  @NotifyFullReload
  public ImportResultResponse importRules(List<CreateRuleRequest> requests) {
    log.debug("Importing {} rules", requests.size());
    validateImport(requests);

    int created = 0;
    int updated = 0;
    try {
      // Finish domain and storage preservation validation before the first write: DTO validation
      // alone does not cover engine invariants or existing extended policy fields.
      List<PreparedImport> prepared = new ArrayList<>(requests.size());
      for (int index = 0; index < requests.size(); index++) {
        CreateRuleRequest request = requests.get(index);
        Optional<RateLimitRule> existing =
            studioRuleRepository.findById(
                studioRuleRepository.normalizeRuleSetId(request.ruleSetId()), request.id());
        Long expectedVersion = existing.map(RuleVersions::versionOf).orElse(null);
        long nextVersion =
            expectedVersion == null ? RuleVersions.INITIAL_VERSION + 1 : expectedVersion + 1;
        try {
          RateLimitRule rule = toEntity(request, nextVersion, existing.orElse(null));
          requireCountable(rule);
          if (expectedVersion != null) {
            studioRuleRepository.validateReplace(rule, expectedVersion);
          }
          prepared.add(new PreparedImport(rule, expectedVersion));
        } catch (IllegalArgumentException | InvalidRuleConfigException invalid) {
          throw importRefusal(index, request, null, invalid.getMessage(), null);
        } catch (InvalidRuleException invalid) {
          throw importRefusal(index, request, invalid);
        }
      }
      for (PreparedImport item : prepared) {
        RateLimitRule rule = item.rule();
        if (item.expectedVersion() != null) {
          if (!replaceOrThrow(rule, item.expectedVersion())) {
            throw new RuleVersionMismatchException(
                rule.getId(),
                item.expectedVersion(),
                RuleVersions.versionOf(
                    findRuleOrThrow(rule.getId(), rule.getRuleSetIdOrNull(), true)));
          }
          updated++;
        } else {
          if (!studioRuleRepository.insertIfAbsent(rule)) {
            throw new RuleAlreadyExistsException(rule.getId());
          }
          created++;
        }
      }
    } catch (InvalidRuleException | RuleVersionMismatchException | RuleAlreadyExistsException e) {
      throw e;
    } catch (Exception e) {
      throw new StorageOperationException("import", e.getMessage(), e);
    }
    log.info("Imported rules: created={}, updated={}", created, updated);
    return new ImportResultResponse(requests.size(), created, updated);
  }

  /**
   * Run a server side dry-run of a rule against a synthetic burst.
   *
   * <p>The computation is pure arithmetic on the rule bands and never touches Redis. Each band is
   * modelled as a token bucket that starts full and refills {@code capacity} tokens per {@code
   * windowSeconds}, so the tokens available to a burst spread over {@code seconds} are {@code
   * capacity + floor(capacity / windowSeconds * seconds)}. The most restrictive band decides the
   * outcome. Sliding window and fixed window bands are computed the same way, so their numbers are
   * only an approximation. Each band in the result names its configured algorithm.
   *
   * @param id the rule ID
   * @param request the burst description
   * @return the simulated outcome per band
   * @throws RuleNotFoundException if rule not found
   */
  public SimulationResponse simulate(String id, SimulateRequest request) {
    return simulateInternal(id, request, null, false);
  }

  public SimulationResponse simulate(String ruleSetId, String id, SimulateRequest request) {
    return simulateInternal(id, request, ruleSetId, true);
  }

  private SimulationResponse simulateInternal(
      String id, SimulateRequest request, String ruleSetId, boolean scoped) {
    log.debug(
        "Simulating rule {} with {} requests over {}s", id, request.requests(), request.seconds());
    RateLimitRule rule = findRuleOrThrow(id, ruleSetId, scoped);

    long requests = request.requests();
    long seconds = request.seconds();
    List<BandSimulationResponse> bands = new ArrayList<>();
    long mostRestrictiveAvailable = Long.MAX_VALUE;
    boolean allowed = true;

    for (RateLimitBand band : rule.getBands()) {
      long available = availableTokens(band, seconds);
      boolean exceeded = requests > available;
      bands.add(
          new BandSimulationResponse(
              band.getLabel(),
              band.getWindow().toSeconds(),
              band.getCapacity(),
              band.getAlgorithm().name(),
              available,
              Math.min(requests, available),
              Math.max(0, available - requests),
              exceeded));
      allowed = allowed && !exceeded;
      mostRestrictiveAvailable = Math.min(mostRestrictiveAvailable, available);
    }

    // RateLimitRule guarantees at least one band, so mostRestrictiveAvailable is always assigned.
    return new SimulationResponse(
        id,
        requests,
        seconds,
        allowed,
        Math.min(requests, mostRestrictiveAvailable),
        Math.max(0, mostRestrictiveAvailable - requests),
        bands);
  }

  /**
   * Tokens a band offers to a burst spread over {@code seconds}, starting from a full bucket.
   *
   * <p>Computed with exact integer arithmetic ({@code capacity + floor(capacity * seconds /
   * windowSeconds)}) and saturated at {@link Long#MAX_VALUE} instead of overflowing.
   */
  private long availableTokens(RateLimitBand band, long seconds) {
    long capacity = band.getCapacity();
    long windowSeconds = band.getWindow().toSeconds();
    if (windowSeconds <= 0) {
      return capacity;
    }
    try {
      long whole = Math.multiplyExact(capacity / windowSeconds, seconds);
      long fraction = Math.multiplyExact(capacity % windowSeconds, seconds) / windowSeconds;
      return Math.addExact(capacity, Math.addExact(whole, fraction));
    } catch (ArithmeticException overflow) {
      return Long.MAX_VALUE;
    }
  }

  private RateLimitRule findRuleOrThrow(String id, String ruleSetId, boolean scoped) {
    try {
      return (scoped
              ? studioRuleRepository.findById(ruleSetId, id)
              : studioRuleRepository.findById(id))
          .orElseThrow(() -> new RuleNotFoundException(id));
    } catch (RuleNotFoundException | AmbiguousRuleException e) {
      throw e;
    } catch (Exception e) {
      throw new StorageOperationException("findById", e.getMessage(), e);
    }
  }

  private boolean replaceOrThrow(RateLimitRule rule, long expectedVersion) {
    try {
      return studioRuleRepository.replaceIfVersionMatches(rule, expectedVersion);
    } catch (InvalidRuleException e) {
      throw e;
    } catch (Exception e) {
      throw new StorageOperationException("update", e.getMessage(), e);
    }
  }

  private long resolveExpectedVersion(Long bodyVersion, Long ifMatchVersion) {
    if (bodyVersion != null) {
      return bodyVersion;
    }
    if (ifMatchVersion != null) {
      return ifMatchVersion;
    }
    throw new InvalidRuleException(
        "version", "is required for updates; send it in the body or as an If-Match header");
  }

  private record PreparedImport(RateLimitRule rule, Long expectedVersion) {}

  private record RuleIdentity(String ruleSetId, String id) {}

  private void validateCreationSet(String ruleSetId) {
    if (ruleSetId != null && ruleSetId.isBlank()) {
      throw new InvalidRuleException("ruleSetId", "must not be blank");
    }
  }

  private void validateImport(List<CreateRuleRequest> requests) {
    Set<RuleIdentity> ids = new HashSet<>();
    for (int index = 0; index < requests.size(); index++) {
      CreateRuleRequest request = requests.get(index);
      try {
        validateCreationSet(request.ruleSetId());
      } catch (InvalidRuleException invalid) {
        throw importRefusal(index, request, invalid);
      }
      if (!ids.add(
          new RuleIdentity(
              studioRuleRepository.normalizeRuleSetId(request.ruleSetId()), request.id()))) {
        throw new InvalidRuleException(
            "rules", "duplicate rule identity in import: " + request.id());
      }
      try {
        validateBands(request.bands());
      } catch (InvalidRuleException invalid) {
        throw importRefusal(index, request, invalid);
      }
    }
  }

  // One import can hold many rules, so a refusal names the rule and its position in the batch.
  private static InvalidRuleException importRefusal(
      int index, CreateRuleRequest request, String field, String reason, String code) {
    return new InvalidRuleException(
        "rules[" + index + "]" + (field == null ? "" : "." + field),
        "rule " + request.id() + ": " + reason,
        code);
  }

  private static InvalidRuleException importRefusal(
      int index, CreateRuleRequest request, InvalidRuleException invalid) {
    return importRefusal(
        index, request, invalid.getField(), invalid.getReason(), invalid.getCode());
  }

  /**
   * Refuses to store a rule that is on and that services with Redis cannot count. A rule that is
   * off may keep such a limit, because switching it off is the quickest way out when it already
   * stops the requests of its rule set.
   */
  private void requireCountable(RateLimitRule rule) {
    List<RateLimitBand> bands = rule.getBands();
    for (int index = 0; index < bands.size(); index++) {
      if (stopsServices(rule, bands.get(index))) {
        throw new InvalidRuleException(
            "bands[" + index + "].capacity",
            TokenBucketBound.describe(bands.get(index)),
            RuleProblem.TOKEN_BUCKET_TOO_LARGE.name());
      }
    }
  }

  private boolean stopsServices(RateLimitRule rule, RateLimitBand band) {
    return checkRedisLimits && rule.isEnabled() && TokenBucketBound.exceededBy(band);
  }

  private void validateBands(List<RateBandRequest> bands) {
    Set<Long> windows = new HashSet<>();
    for (RateBandRequest band : bands) {
      if (!windows.add(band.windowSeconds())) {
        throw new InvalidRuleException(
            "bands", "duplicate band window: " + band.windowSeconds() + " seconds");
      }
    }
  }

  private static boolean holdsWindowsOf(RateLimitRule rule, List<RateBandRequest> requested) {
    return rule.getBands().stream()
        .map(band -> band.getWindow().toSeconds())
        .toList()
        .equals(requested.stream().map(RateBandRequest::windowSeconds).toList());
  }

  private RuleResponse toResponse(RateLimitRule rule) {
    return toResponse(rule, rule.getAttributes());
  }

  private RuleResponse toResponse(RateLimitRule rule, Map<String, Object> stored) {
    List<RateBandResponse> bands =
        rule.getBands().stream()
            .map(
                band ->
                    new RateBandResponse(
                        band.getWindow().toSeconds(),
                        band.getCapacity(),
                        band.getLabel(),
                        band.getAlgorithm().name(),
                        band.getQuotaPeriod() == null ? null : band.getQuotaPeriod().name()))
            .toList();

    List<String> tags = extractTags(stored);

    // The optimistic locking token is surfaced as a dedicated field, not as a free-form attribute.
    Map<String, Object> attributes = new HashMap<>(stored);
    attributes.remove(RuleVersions.VERSION_ATTRIBUTE);
    SharedPlaceholder.removeFrom(attributes);

    return new RuleResponse(
        rule.getId(),
        rule.getName(),
        rule.isEnabled(),
        rule.getScope().name(),
        rule.getKeyStrategyId(),
        rule.getOnLimitExceedPolicy().name(),
        bands,
        rule.getRuleSetIdOrNull(),
        tags,
        attributes,
        RuleVersions.versionOf(rule),
        problemsOf(rule));
  }

  private List<RuleProblem> problemsOf(RateLimitRule rule) {
    List<RuleProblem> problems = new ArrayList<>();
    if (SharedPlaceholder.marks(rule)) {
      problems.add(RuleProblem.UNNAMED_LIMITS);
    }
    if (rule.getBands().stream().anyMatch(band -> stopsServices(rule, band))) {
      problems.add(RuleProblem.TOKEN_BUCKET_TOO_LARGE);
    }
    return problems;
  }

  private RateLimitRule toEntity(CreateRuleRequest request, long version, RateLimitRule existing) {
    return toEntity(
        request.id(),
        request.name(),
        request.enabled(),
        request.scope(),
        request.keyStrategyId(),
        request.onLimitExceedPolicy(),
        request.bands(),
        studioRuleRepository.normalizeRuleSetId(request.ruleSetId()),
        request.tags(),
        request.attributes(),
        version,
        existing);
  }

  private RateLimitRule toEntity(
      String id, UpdateRuleRequest request, long version, RateLimitRule existing) {
    return toEntity(
        id,
        request.name(),
        request.enabled(),
        request.scope(),
        request.keyStrategyId(),
        request.onLimitExceedPolicy(),
        request.bands(),
        existing.getRuleSetIdOrNull(),
        request.tags(),
        request.attributes(),
        version,
        existing);
  }

  private RateLimitRule toEntity(
      String id,
      String name,
      boolean enabled,
      String scope,
      String keyStrategyId,
      String onLimitExceedPolicy,
      List<RateBandRequest> bandRequests,
      String ruleSetId,
      List<String> tags,
      Map<String, Object> attributes,
      long version,
      RateLimitRule existing) {

    Map<String, Object> attrs = attributes != null ? new HashMap<>(attributes) : new HashMap<>();
    if (tags != null) {
      attrs.put("tags", tags);
    }
    attrs.put(RuleVersions.VERSION_ATTRIBUTE, version);

    RateLimitRule.Builder builder =
        RateLimitRule.builder(id)
            .name(name)
            .enabled(enabled)
            .scope(LimitScope.valueOf(scope))
            .keyStrategyId(keyStrategyId)
            .onLimitExceedPolicy(OnLimitExceedPolicy.valueOf(onLimitExceedPolicy))
            .ruleSetId(ruleSetId)
            .attributes(attrs);

    if (existing != null) {
      requireDroppedBandsAllowed(bandRequests, existing);
    }
    bandRequests.forEach(b -> builder.addBand(toBand(b, existing)));

    return builder.build();
  }

  /**
   * Refuses an edit that would drop a stored band and lose its policy. A stored band is dropped
   * when no request band matches it. A calendar quota band may not be dropped, because its calendar
   * fields are read only here and every repository must keep them. A sliding window or fixed window
   * band may not be dropped while a band without an algorithm is added, because that band is new
   * and uses the token bucket. A client that predates the algorithm field sends such a band when it
   * renames a band or changes the window of an unlabelled band.
   */
  private static void requireDroppedBandsAllowed(
      List<RateBandRequest> requests, RateLimitRule existing) {
    List<RateLimitBand> stored = existing.getBands();
    Set<Integer> kept = new HashSet<>();
    boolean newBandWithoutAlgorithm = false;
    for (RateBandRequest request : requests) {
      boolean matched = false;
      for (int i = 0; i < stored.size(); i++) {
        if (sameBand(request, stored.get(i))) {
          kept.add(i);
          matched = true;
        }
      }
      newBandWithoutAlgorithm |= !matched && algorithmOf(request.algorithm()) == null;
    }
    List<RateLimitBand> dropped = new ArrayList<>();
    for (int i = 0; i < stored.size(); i++) {
      if (!kept.contains(i)) {
        dropped.add(stored.get(i));
      }
    }
    for (RateLimitBand band : dropped) {
      if (band.getQuotaPeriod() != null) {
        throw new InvalidRuleException(
            "bands",
            "cannot remove or rename the calendar quota band "
                + describe(band)
                + " through the legacy DTO; keep its label, or its window when it has no label");
      }
    }
    if (!newBandWithoutAlgorithm) {
      return;
    }
    for (RateLimitBand band : dropped) {
      if (band.getAlgorithm() != RateLimitAlgorithm.TOKEN_BUCKET) {
        throw new InvalidRuleException(
            "bands",
            "send the algorithm when renaming a band, changing the window of an unlabelled band"
                + " or adding a band in its place; stored band "
                + describe(band)
                + " uses "
                + band.getAlgorithm()
                + " and a band sent without an algorithm would replace it with TOKEN_BUCKET");
      }
    }
  }

  private static String describe(RateLimitBand band) {
    return BandIdentity.hasExplicitLabel(band.getLabel())
        ? band.getLabel()
        : "with a " + band.getWindow().toSeconds() + " second window";
  }

  /**
   * Builds a band from the request. A band sent without an algorithm keeps the algorithm of the
   * stored band it updates, or uses the token bucket when it is new. The read only settings of the
   * stored band are carried over while the algorithm stays the same, so the response describes the
   * stored band. A calendar quota band keeps its window and the fixed window for every repository.
   * The repository merge decides what is written.
   */
  private static RateLimitBand toBand(RateBandRequest request, RateLimitRule existing) {
    RateLimitBand stored = existing == null ? null : storedBand(request, existing);
    RateLimitAlgorithm algorithm = algorithmOf(request.algorithm());
    if (algorithm == null && stored != null) {
      algorithm = stored.getAlgorithm();
    }
    if (stored != null && stored.getQuotaPeriod() != null) {
      requireCalendarQuotaUnchanged(request, stored, algorithm);
    }
    RateLimitBand.Builder builder =
        RateLimitBand.builder(Duration.ofSeconds(request.windowSeconds()), request.capacity())
            .label(labelOf(request, stored));
    if (algorithm != null) {
      builder.algorithm(algorithm);
    }
    if (stored != null && stored.getAlgorithm() == algorithm) {
      builder
          .quotaPeriod(stored.getQuotaPeriod())
          .zoneId(stored.getZoneId())
          .slidingWindowBuckets(stored.getSlidingWindowBuckets());
    }
    return builder.build();
  }

  /**
   * A band sent without a label keeps the label of the stored band it updates. A new one gets the
   * empty label, because core would store the same placeholder for each of them and refuse to load
   * a rule with two.
   */
  private static String labelOf(RateBandRequest request, RateLimitBand stored) {
    if (request.label() != null) {
      return request.label();
    }
    return stored == null ? "" : stored.getLabel();
  }

  private static RateLimitAlgorithm algorithmOf(String name) {
    if (name == null || name.isBlank()) {
      return null;
    }
    try {
      return RateLimitAlgorithm.valueOf(name);
    } catch (IllegalArgumentException unknown) {
      throw new InvalidRuleException("bands", "unknown algorithm: " + name);
    }
  }

  // Calendar quota settings stay read only in this editor, so the calendar fields stay valid.
  private static void requireCalendarQuotaUnchanged(
      RateBandRequest request, RateLimitBand stored, RateLimitAlgorithm algorithm) {
    if (request.windowSeconds() != stored.getWindow().toSeconds()) {
      throw new InvalidRuleException(
          "bands", "cannot change a calendar quota duration through the legacy DTO");
    }
    if (algorithm != RateLimitAlgorithm.FIXED_WINDOW) {
      throw new InvalidRuleException(
          "bands",
          "cannot change the algorithm of a calendar quota band through the legacy DTO; "
              + "it must stay FIXED_WINDOW");
    }
  }

  /** Finds the stored band the request updates, with the same identity rule as the merge. */
  private static RateLimitBand storedBand(RateBandRequest request, RateLimitRule existing) {
    List<RateLimitBand> matches =
        existing.getBands().stream().filter(stored -> sameBand(request, stored)).toList();
    return matches.size() == 1 ? matches.getFirst() : null;
  }

  private static boolean sameBand(RateBandRequest request, RateLimitBand stored) {
    return BandIdentity.sameBand(
        request.label(),
        request.windowSeconds(),
        stored.getLabel(),
        stored.getWindow().toSeconds());
  }

  /** Reports a rule the core model refuses as a bad request instead of a storage failure. */
  private static RateLimitRule checked(Supplier<RateLimitRule> entity) {
    try {
      return entity.get();
    } catch (IllegalArgumentException | InvalidRuleConfigException invalid) {
      throw new InvalidRuleException(invalid.getMessage());
    }
  }

  @SuppressWarnings("unchecked")
  private List<String> extractTags(Map<String, Object> attributes) {
    if (attributes == null || !attributes.containsKey("tags")) {
      return List.of();
    }
    Object tags = attributes.get("tags");
    if (tags instanceof List) {
      return ((List<?>) tags)
          .stream()
              .filter(t -> t instanceof String)
              .map(t -> (String) t)
              .collect(Collectors.toList());
    }
    return List.of();
  }
}
