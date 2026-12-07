# Draft. Restates the approved OpenAPI operation ingestWebhook.

Feature: Webhook intake
  As an application
  I want each webhook delivery applied once
  So that a provider retry does not repeat the business effect

  @op:ingestWebhook @happy
  Scenario: a verified delivery returns the handler result
    Given a source "github" with a valid signature
    And delivery "delivery-1001" has not been seen
    When the provider delivers that webhook
    Then the handler result is returned
    And the delivery is stored as completed
    And the idempotency row expires seven days after it was created

  @op:ingestWebhook @edge
  Scenario: the same delivery returns the stored result
    Given a source "github" has completed delivery "delivery-1001"
    When the provider delivers the same body for that delivery again
    Then the stored handler result is returned
    And the handler does not run again

  @op:ingestWebhook @unhappy
  Scenario: a verified delivery without an idempotency key is rejected
    Given a source "github" with a valid signature
    And the delivery has no idempotency key
    When the provider delivers that webhook
    Then the delivery is rejected with HTTP 400
    And no idempotency record is stored

  @op:ingestWebhook @unhappy
  Scenario: a bad signature is rejected before idempotency
    Given a source "github" whose signature does not verify
    When the provider delivers a webhook
    Then the delivery is rejected with HTTP 401
    And no idempotency record is stored

  @op:ingestWebhook @unhappy
  Scenario: a Stripe delivery outside the timestamp tolerance is rejected
    Given a source "stripe" with a valid signature
    And the signed timestamp is older than the tolerance
    When the provider delivers that webhook
    Then the delivery is rejected with HTTP 401
    And no idempotency record is stored

  @op:ingestWebhook @unhappy
  Scenario: a different body for a completed delivery is rejected
    Given a source "github" has completed delivery "delivery-1001"
    When the provider delivers a different body for that same delivery
    Then the delivery is rejected with HTTP 422 as a fingerprint mismatch
    And the stored result is left unchanged

  @op:ingestWebhook @unhappy
  Scenario: a delivery still in progress is rejected
    Given a source "github" has delivery "delivery-1001" in progress with a valid lease
    When the provider delivers that delivery again
    Then the delivery is rejected with HTTP 409 until the lease ends
    And the caller receives a Retry-After header with how many whole seconds to wait

  @op:ingestWebhook @edge
  Scenario: a body above the source limit is rejected
    Given a source "github" whose body limit is 1 MiB
    When the provider delivers a body larger than that limit
    Then the delivery is rejected
    And the response status is 413

  @op:ingestWebhook @unhappy
  Scenario: a handler failure rolls the delivery back and a later delivery runs
    Given a source "github" with a valid signature
    And delivery "delivery-1001" has not been seen
    And the handler fails the next delivery
    When the provider delivers that webhook
    Then the delivery is rejected
    And no idempotency record is stored
    When the provider delivers that webhook again
    Then the handler result is returned
    And the delivery is stored as completed
    And the handler ran again after the failure

  @op:ingestWebhook @edge
  Scenario: overlapping deliveries of the same key run the handler once
    Given a source "github" with a valid signature
    And delivery "delivery-overlap" has not been seen
    When two providers deliver that webhook before the first handler finishes
    Then both callers receive the handler result
    And the handler runs once
    And the delivery is stored as completed

  @op:ingestWebhook @edge
  Scenario: a stored response older than 24 hours replays with an empty body
    Given a source "github" has completed delivery "delivery-1001"
    And the stored response is 24 hours old
    When the provider delivers the same body for that delivery again
    Then the replay body is empty
    And the delivery is completed with an empty stored body
    And the handler does not run again

  @op:ingestWebhook @edge
  Scenario: a handler result above 64 KB is stored without a body
    Given a source "github" with a valid signature
    And delivery "delivery-1001" has not been seen
    And the next handler result is larger than 64 KB
    When the provider delivers that webhook
    Then the caller receives the handler result
    And the delivery is completed with an empty stored body
    When the provider delivers the same body for that delivery again
    Then the replay body is empty
    And the handler does not run again
