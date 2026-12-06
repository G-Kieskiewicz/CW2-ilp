# CW2 Test Plan — Dispatch Manifest Hub

Nov 26, 2026 · @Gabriel

## Scope and ground rules

Appendix F requires tests in seven areas. They are not auto-marked, but they are required work and may be inspected, so this plan lists every case by area with its spec source and the exact values to assert.

| # | Area (Appendix F) | Classes under test | Test style | Spec source |
| --- | --- | --- | --- | --- |
| 1 | Charge calculation incl. rounding | ChargeCalculator | Plain JUnit 5, no Spring | §3.3, §3.4 |
| 2 | Mapper | ManifestMapper, ManifestReader | Plain JUnit 5 (reader needs a Validator) | §2.2, §3.4 |
| 3 | Service tests with mocks | ShipmentRegistrationService, ShipmentQueryService | Mockito mocks of the three interfaces | §3.3, §4.0, Appx E |
| 4 | Tariff client with mocked HTTP server | RestTariffClient, SimulationTariffClient | MockRestServiceServer (already in spring-boot-starter-test) | §3.1 to §3.4 |
| 5 | Controller tests | ManifestController, ShipmentController, ProblemReportAdvice | MockMvc with mocked services | §2.1, Appx E |
| 6 | Repository tests | InMemory fakes, S3ManifestArchive, DynamoShipmentRepository | Contract tests plus mocked SDK clients | §4.1 to §4.3, Appx D |
| 7 | Integration-style | Whole app | SpringBootTest, inmemory profile, simulation tariffs | Appx F last line |

### Ground rules

- Never call the real tariff service. Use simulation mode, a mock server or a mocked TariffClient.
- Every area covers the failure path as well as the happy path (Appendix F, last line).
- Assert money with BigDecimal equality, not compareTo, wherever the spec says two decimals. Scale is part of the requirement: 8.25 must not come back as 8.25000.
- Inject a fixed Clock so registeredAt is predictable (ClockConfig exists for this).
- Name each test after the rule it proves, for example `duplicateManifest_isRejectedBeforeAnythingIsWritten`.
- The three skeleton files in src/test are marked `@Disabled("TODO: implement")`; remove that once each is filled in.

### Shared fixtures

| Fixture | Value |
| --- | --- |
| TRF-1 | Standard, baseFee 4.50, pricePerKg 1.20, fuelSurchargeRate 0.10 |
| TRF-2 | Express, baseFee 6.00, pricePerKg 2.00, fuelSurchargeRate 0.15 |
| Appendix C manifest | manifestNo 4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8, carrierId 9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b, dispatchDate 2026-11-20, parcels TRF-1 at 2.5 kg and TRF-2 at 0.8 kg, extra field carrierInternalNotes |
| Expected pricing | parcel 1 charge 8.25, parcel 2 charge 8.74, totalCharge 16.99, parcelCount 2 |
| Unknown code | TRF-350 (unknown in marking mode); with the simulation client, any code outside TRF-1 to TRF-500 |
| Raw bytes | Keep the manifest as a byte\[\] fixture, including the extra field, to prove it reaches the archive unchanged |

## 1. ChargeCalculator

The spec formula is (baseFee + pricePerKg × weightKg) × (1 + fuelSurchargeRate), rounded half-up to 2 decimals. Plain JUnit, one tariff and one weight in, one BigDecimal out, asserted with equality so the scale is checked.

| # | Case | Tariff (base / perKg / surcharge) | Weight kg | Expected charge | Why |
| --- | --- | --- | --- | --- | --- |
| C1 | Worked example, parcel 1 | 4.50 / 1.20 / 0.10 | 2.5 | 8.25 | §3.3 table; raw product is 8.25000, so this also checks scale 2 |
| C2 | Worked example, parcel 2 | 6.00 / 2.00 / 0.15 | 0.8 | 8.74 | §3.3 table |
| C3 | Rounds half up, not half even | 0.00 / 1.00 / 0.01 | 0.5 | 0.51 | Raw 0.505; half-even would give 0.50 |
| C4 | Half-up where double arithmetic fails | 1.00 / 0 / 0.005 | 1 | 1.01 | Raw 1.005; a double based version gives 1.00 |
| C5 | Rounds down below half | 0.00 / 1.00 / 0.008 | 0.5 | 0.50 | Raw 0.504 |
| C6 | Pads to two decimals | 4 / 3 / 0 (written without decimals) | 2 | 10.00 | Raw 10 has scale 0; must come back as 10.00 |
| C7 | Zero surcharge | 4.50 / 1.20 / 0.00 | 2.5 | 7.50 | Surcharge term is exactly 1 |
| C8 | Heavy parcel | 4.50 / 1.20 / 0.10 | 1000.0 | 1324.95 | (4.50 + 1200.00) × 1.10 |
| C9 | Very light parcel | 4.50 / 1.20 / 0.10 | 0.001 | 4.95 | Raw 4.95132 rounds down |
| C10 | Weight scale does not matter | 4.50 / 1.20 / 0.10 | 2.5, 2.50 and 2.500 | 8.25 each | Same value must give the same result |
| C11 | Base fee dominates | 6.00 / 0.00 / 0.15 | 99 | 6.90 | pricePerKg of zero is allowed by the maths |
| C12 | Pure function | any | any | Same result on repeated calls | No hidden state; the Spring bean is shared |

**Heads-up from reading your code:** `ChargeCalculator.charge` currently returns the raw product with no `setScale(2, RoundingMode.HALF_UP)`, so C1, C3, C4, C5 and C6 will fail as it stands. That is exactly the kind of gap these cases exist to catch.

## 2. Mapper, ManifestReader and validation

The mapper is pure conversion, so test it with plain objects. ManifestReader is where the 400 rules live, so it gets the most cases here.

### ManifestMapper

| # | Method | Case | Expected |
| --- | --- | --- | --- |
| M1 | toTariff | Full TariffResponse for TRF-1 | code, serviceName, baseFee, pricePerKg, fuelSurchargeRate copied exactly; transitDays is not carried into the model |
| M2 | toParcelCharge | RATED parcel | All nine fields filled from the parcel and its tariff; rating RATED; charge equals the parcel's charge |
| M3 | toParcelCharge | UNRATED parcel (tariff null, charge null) | parcelNo, tariffCode and weightKg kept; serviceName, baseFee, pricePerKg, fuelSurchargeRate and charge all null; rating UNRATED (§3.4) |
| M4 | toRecord | Item plus two RATED parcels | shipmentRef, manifestNo, carrierId, dispatchDate, registeredAt, state, parcelCount, totalCharge, manifestKey copied from the item; parcels in input order |
| M5 | toRecord | Mixed RATED and UNRATED parcels | Both parcels present; parcelCount and totalCharge come from the item, not recomputed |
| M6 | toRecord | Empty parcel list | Empty list, not null |
| M7 | toSummary | Any item | Exactly the nine stored attributes; the type has no parcels |
| M8 | all | BigDecimal values | Passed through with the same scale (8.25 stays 8.25, 16.99 stays 16.99) |

### ManifestReader: reading the bytes

Set-up note: a bare `new ObjectMapper()` fails on unknown properties and cannot read LocalDate. Use Spring's configured ObjectMapper (for example in a `@JsonTest`, or built with `findAndAddModules()` and unknown-property failure disabled), otherwise R2 fails for the wrong reason.

| # | Input bytes | Expected | Spec |
| --- | --- | --- | --- |
| R1 | Appendix C manifest | DispatchManifest with manifestNo, carrier, dispatchDate 2026-11-20, originWarehouse EDI-01 and two parcels | §2.2 |
| R2 | Same manifest with carrierInternalNotes and another unknown field | Parses without error; unknown fields ignored (they live only in S3) | §2.2 |
| R3 | Truncated JSON (the N1 body) | Throws a JsonProcessingException, which the advice maps to MALFORMED\_MANIFEST | N1 |
| R4 | Non-JSON text such as `hello` | Same as R3 | §2.2 |
| R5 | dispatchDate `20/11/2026` | Mismatched-input exception, mapped to VALIDATION\_FAILED | Advice |
| R6 | dispatchDate `2026-02-30` | Same as R5 | Advice |
| R7 | weightKg given as the string `heavy` | Same as R5 | Advice |
| R8 | A JSON array or a bare string instead of an object | Mismatched-input exception | Advice |
| R9 | Empty byte array | Decide the rule: spec says unreadable JSON is MALFORMED\_MANIFEST, but the advice maps a mismatched-input exception to VALIDATION\_FAILED. Pin down whichever you intend | §2.2, App E |
| R10 | The JSON literal `null` | Must be a 400, not a 500. The reader passes null to the validator, which throws IllegalArgumentException; expect this test to fail until handled | §1 failure list |
| R11 | Reader never mutates or re-serialises the input array | Same bytes after the call | §4.1 |

### ManifestReader: validation rules

Each case expects a ManifestValidationException whose violations name the offending path, and the violations list is sorted.

| # | Field | Invalid case | Valid boundary to also test |
| --- | --- | --- | --- |
| V1 | manifestNo | missing, empty string, only spaces | any non-blank string |
| V2 | carrier | missing | present |
| V3 | carrier.carrierId | missing, empty, only spaces (N2) | non-blank |
| V4 | carrier.contactEmail | missing, empty, `not-an-email` (N3), `a@` , `@b.com` | `ops@campus-couriers.example` |
| V5 | carrier.name | not validated: absent name is accepted | present |
| V6 | dispatchDate | missing | `2026-11-20` |
| V7 | parcels | missing, `[]` (N4) | one parcel |
| V8 | parcels\[i\] | a null element | all non-null |
| V9 | parcels\[i\].tariffCode | missing, empty, only spaces | `TRF-1` |
| V10 | parcels\[i\].weightKg | missing, `0` (N5), `0.0`, `-1`, `-0.001` | `0.001`, `0.8`, `2.5` |
| V11 | originWarehouse | not validated: absent is accepted | present |
| V12 | Several failures at once | Every violation is reported in one exception, not just the first | n/a |
| V13 | Violation text | Contains the property path, for example `parcels[0].weightKg` | n/a |
| V14 | Second parcel invalid | The path shows index 1, proving each element is validated | n/a |

Do not assert on borderline addresses such as `a@b`; Hibernate Validator accepts some of them and the spec only says "a valid email address".

## 3. ShipmentRegistrationService (mocks)

This is the core of the coursework and where §4.0 lives: duplicate check, archive, price, write, clean up. Mock ShipmentRepository, ManifestArchive and TariffClient; use the real ChargeCalculator and ManifestMapper so pricing is genuinely exercised; inject a fixed Clock (2026-11-20T09:15:00Z, matching the spec example).

### Happy path

| # | Case | Expected |
| --- | --- | --- |
| S1 | Appendix C manifest, tariff client returns TRF-1 and TRF-2 | Record has both parcels RATED, charges 8.25 and 8.74, totalCharge 16.99, parcelCount 2, state REGISTERED |
| S2 | Identity fields | manifestNo, carrierId and dispatchDate copied from the manifest; registeredAt equals the fixed clock's instant |
| S3 | shipmentRef | Parses as a UUID; differs from manifestNo; two registrations get two different refs |
| S4 | manifestKey | Equals `manifests/{carrierId}/{shipmentRef}.json` with the same shipmentRef as the record |
| S5 | Archive call | archive is called once with that key and bytes equal to the raw input, including carrierInternalNotes (§4.1) |
| S6 | Repository call | put is called once with an item whose nine fields match the record, and the same manifestKey as the archive call |
| S7 | parcelNo | 1-based, in manifest order |
| S8 | Tariff lookups | One findTariff call per parcel with that parcel's code, in order; a code used twice is looked up twice |
| S9 | Raw bytes are not rebuilt | Pass bytes containing an unknown field; the archived array still contains it, proving the service never re-serialises the DTO |
| S10 | Success leaves no trace of clean-up | remove is never called |
| S11 | Many parcels | 100 parcels gives parcelCount 100 and 100 lookups |

### Pricing failure (UNRATED)

| # | Case | Expected |
| --- | --- | --- |
| U1 | TRF-1 at 2.5 kg plus TRF-350 at 1.0 kg, TRF-350 returns empty (P7) | Parcel 1 RATED 8.25; parcel 2 UNRATED with serviceName, baseFee, pricePerKg, fuelSurchargeRate and charge null; parcelCount 2; totalCharge 8.25 |
| U2 | UNRATED parcel keeps its data | parcelNo 2, tariffCode TRF-350 and weightKg 1.0 survive (§3.4: not dropped) |
| U3 | Every parcel UNRATED | Registration still completes with 201 semantics; totalCharge is numerically zero; parcelCount equals the number of parcels |
| U4 | UNRATED first, RATED second | Order and parcelNo preserved; total counts only the RATED one |
| U5 | UNRATED registration still archives and puts | archive once, put once, remove never |
| U6 | totalCharge is a sum of rounded charges | Three parcels that each round to 0.51 (raw 0.505) give 1.53, not 1.52 (rounding the raw sum would give 1.52) |
| U7 | calculator not called for UNRATED | No charge is computed for an empty tariff |

### Duplicate manifest (409)

| # | Case | Expected |
| --- | --- | --- |
| D1 | manifestExists returns true | DuplicateManifestException with the manifestNo in its message |
| D2 | Nothing written | archive, put, remove and findTariff are never called |
| D3 | Lookup uses the manifestNo of the incoming manifest | manifestExists is called with that exact string |
| D4 | Duplicate is checked first | It happens before any other collaborator is touched (see ordering below) |

### Failure clean-up (§4.0 step 6)

| # | Case | Expected |
| --- | --- | --- |
| F1 | put throws a RuntimeException | remove is called once with exactly the key that archive received |
| F2 | Same | The original exception is rethrown, no record is returned |
| F3 | put throws and remove also throws | The caller still sees the original put failure, not the clean-up failure |
| F4 | tariffClient throws unexpectedly mid-pricing | Clean-up still removes the archived object and the exception propagates (a stricter reading of "never leave an orphan") |
| F5 | archive itself throws | Exception propagates; put is never called; remove is never called because nothing was written |
| F6 | Failure on the second of three parcels | No partial item is written; remove called once |

### Order of operations (§4.0)

Verify the call sequence with an ordered verification across the mocks, because the order is itself a requirement:

1. manifestExists on the repository
2. archive on the archive (before any pricing)
3. findTariff for each parcel, in manifest order
4. put on the repository (after all pricing)
5. only on failure, remove on the archive

### Logging (Appendix E)

Optional but cheap with Spring Boot's output capture: a successful registration logs both shipmentRef and manifestNo; each UNRATED parcel logs the manifestNo and tariff code; a failed write logs the manifestNo and manifestKey before cleaning up.

## 4. ShipmentQueryService (mocks)

Covers P4 to P9 and N6 to N8 at service level. Mock ShipmentRepository and ManifestArchive, use the real mapper. The deletion policy in your class comment (item first, then manifest, S3 failure logged but not fatal, answer 204) is the rule these cases pin down.

| # | Method | Case | Expected |
| --- | --- | --- | --- |
| Q1 | find | Repository returns an item | ShipmentSummary with all nine fields; repository asked with the exact shipmentRef |
| Q2 | find | Repository returns empty | ShipmentNotFoundException; message contains the shipmentRef (§2.2 example text) |
| Q3 | find | Does not touch the archive | archive has no interactions |
| Q4 | listByCarrier | Repository returns three items already ordered oldest first | Summaries come back in the same order; the service does not reorder or drop any |
| Q5 | listByCarrier | Carrier with no shipments | Empty list, no exception (this becomes 200 with `[]`) |
| Q6 | listByCarrier | Repository called with the exact carrierId | Verified, once |
| Q7 | manifest | Item exists and archive returns bytes | The same bytes, byte for byte; fetch called with the item's manifestKey, not a rebuilt key |
| Q8 | manifest | Unknown shipmentRef (N7) | ShipmentNotFoundException; archive.fetch never called |
| Q9 | manifest | Item exists but the S3 object is missing (fetch returns empty) | ShipmentNotFoundException (404 per §2.1) |
| Q10 | delete | Existing shipment | repository.remove(shipmentRef) then archive.remove(manifestKey), in that order |
| Q11 | delete | Unknown shipmentRef (N8) | ShipmentNotFoundException; neither remove is called |
| Q12 | delete | archive.remove throws | No exception reaches the caller (policy); the item is already removed |
| Q13 | delete | repository.remove throws | Exception propagates and archive.remove is never called, so the evidence is not lost when the index delete fails |
| Q14 | delete | Called twice against a fake that really stores state | First succeeds, second throws ShipmentNotFoundException (P8 then P9 behaviour) |
| Q15 | all | Logging (Appendix E) | Failed S3 delete logs shipmentRef and manifestKey; a successful deletion should also be logged with the shipmentRef |

Note from reading your code: `delete` only logs when the S3 delete fails. Appendix E says deletions are logged, so Q15's success case will fail until you add a log line.

## 5. Tariff clients

The contract (§3.1, §3.2, §3.4): a 200 becomes a Tariff, and a 404, a timeout, a 5xx or any other failure becomes an empty Optional. The client must never throw. These tests must not touch the real tariff service.

### RestTariffClient with a mocked HTTP server

Set-up options, in order of effort: Spring's MockRestServiceServer bound to the RestClient.Builder (no new dependency, and it can simulate an IOException); and for one real timeout test, the JDK's built-in `com.sun.net.httpserver.HttpServer` on a free port with a slow handler, using a RestClient built the same way TariffClientConfig builds it. WireMock or MockWebServer would work but need a pom change.

| # | Server behaviour | Expected | Spec |
| --- | --- | --- | --- |
| T1 | 200 with the TRF-1 JSON | Optional holds code TRF-1, serviceName Standard, baseFee 4.50, pricePerKg 1.20, fuelSurchargeRate 0.10 | §3.1 |
| T2 | Request sent | Exactly one GET to `/tariffs/TRF-1` under the base URL, Accept application/json | §3.1 |
| T3 | 200 with extra fields | Extra fields ignored | §3.1 |
| T4 | 200 where numbers are written with trailing zeros | Values equal by compareTo to 4.50, 1.20, 0.10; no double rounding artefacts | §3.1 |
| T5 | 404 | Optional.empty, no exception | §3.4 |
| T6 | 500 | Optional.empty | §3.4 |
| T7 | 503 | Optional.empty | §3.4 |
| T8 | Any other 4xx such as 400 or 429 | Optional.empty | §3.4 |
| T9 | Connection-level IOException | Optional.empty | §3.4 |
| T10 | Real slow server (handler sleeps longer than the configured timeout, e.g. 200 ms vs 3 s) | Returns empty after roughly the timeout, not after the sleep | §3.2 |
| T11 | Connection refused (nothing listening on the port) | Optional.empty | §3.4 |
| T12 | 200 with an empty body | Optional.empty | §3.4 |
| T13 | 200 with HTML or invalid JSON | Optional.empty | §3.4 |
| T14 | 200 with a JSON object missing baseFee, pricePerKg or fuelSurchargeRate | Should be empty (an unusable answer is an error). As written the client returns a Tariff with null fees and the service then fails on null arithmetic, so expect this one to fail | §3.4 |
| T15 | Every failure mode above | Parameterise one test over all of them asserting it never throws | §3.2 |
| T16 | Request count | Each findTariff call makes exactly one request; no retries unless you add them on purpose | §3.3 |
| T17 | Odd codes (space, slash) | No exception escapes; assert whatever encoding you chose | §3.2 |

### SimulationTariffClient

The simulation knows TRF-1 to TRF-500, so unlike the marking run **TRF-350 is a known code here**. Use TRF-501 for "unknown". Expected values follow the catalogue formula in the class (four tiers, step adjustments).

| # | Code | Expected |
| --- | --- | --- |
| SIM1 | TRF-1 | Standard, 4.50, 1.20, 0.10 (matches the spec's reference values) |
| SIM2 | TRF-2 | Express, 6.00, 2.00, 0.15 (matches the spec) |
| SIM3 | TRF-3 | Freight, 12.00, 0.60, 0.08 |
| SIM4 | TRF-4 | Economy, 3.10, 0.85, 0.05 (first code with a step adjustment) |
| SIM5 | TRF-500 | Present: Economy, 3.50, 0.80, 0.05 (upper boundary) |
| SIM6 | TRF-501 and TRF-1000 | Empty |
| SIM7 | TRF-0 | Empty (lower boundary) |
| SIM8 | `trf-1`, `TRF-`, `TRF-abc`, `ABC-1`, empty string, ` TRF-1  ` (trailing space), `TRF--1` | Empty for each |
| SIM9 | `TRF-99999999999` | Must be empty. The regex accepts it and Integer.parseInt then throws NumberFormatException; expect this to fail until fixed |
| SIM10 | `TRF-01` | Decide whether leading zeros are valid. Currently it returns a tariff for 1 with code TRF-01 |
| SIM11 | Every code 1 to 500 | Present, returned code equals the requested code, serviceName is one of Economy, Standard, Express, Freight, all fees positive |
| SIM12 | Every code 501 to 1000 | Empty |
| SIM13 | Same code twice | Equal tariffs (deterministic) |
| SIM14 | null | The service never passes null (validation blocks it); decide whether to return empty or leave the NPE and document it |

## 6. Controllers and ProblemReportAdvice (MockMvc)

These prove the HTTP contract: status codes, JSON shape and the ProblemReport for every failure. Slice the context with `@WebMvcTest` for ManifestController and ShipmentController, import ProblemReportAdvice and a fixed Clock, and mock the two services with `@MockitoBean` (Spring Boot 3.4 deprecates `@MockBean`). Import the real ManifestReader so the validation cases run through genuine Jackson and Bean Validation. Every error response is asserted for all four fields: errorCode, detail, occurredAt (the fixed clock) and path (the request URI).

### POST /dispatch/manifests

| # | Request | Expected status | Expected body and side effects |
| --- | --- | --- | --- |
| CM1 | Appendix C manifest, service mocked to return the P2 record | 201 | JSON with shipmentRef, manifestNo, carrierId, dispatchDate `2026-11-20`, registeredAt as an ISO string (not a number), state `REGISTERED`, parcelCount 2, totalCharge as a JSON number 16.99, manifestKey, and two parcels |
| CM2 | Same, service returns an UNRATED parcel | 201 | That parcel's serviceName, baseFee, pricePerKg, fuelSurchargeRate and charge are present as JSON null, rating `UNRATED` (§3.4) |
| CM3 | Same as CM1 | 201 | The byte array passed to the service equals the request body exactly, including carrierInternalNotes (capture the argument) |
| CM4 | Truncated JSON (N1) | 400 | errorCode `MALFORMED_MANIFEST`; registration service never called |
| CM5 | Missing carrier.carrierId (N2) | 400 | `VALIDATION_FAILED`; violations contains an entry for the carrierId path; service never called |
| CM6 | contactEmail `not-an-email` (N3) | 400 | `VALIDATION_FAILED`, violation for contactEmail |
| CM7 | `parcels: []` (N4) | 400 | `VALIDATION_FAILED`, violation for parcels |
| CM8 | weightKg 0 (N5), and separately -1 | 400 | `VALIDATION_FAILED`, violation for parcels\[0\].weightKg |
| CM9 | Missing manifestNo, and separately blank | 400 | `VALIDATION_FAILED` |
| CM10 | dispatchDate not an ISO date | 400 | `VALIDATION_FAILED` (wrong-type handler) |
| CM11 | Several invalid fields at once | 400 | All violations listed in one response |
| CM12 | Service throws DuplicateManifestException (N9) | 409 | `DUPLICATE_MANIFEST`; detail names the manifestNo |
| CM13 | Service throws an unexpected RuntimeException | 500 | `INTERNAL_ERROR`; detail is generic, no stack trace or exception text leaks |
| CM14 | Empty request body | 400 expected | Spec treats unreadable input as a 400. Spring raises HttpMessageNotReadableException here, which currently falls into the catch-all and returns 500; expect this to fail until handled |
| CM15 | Body is the JSON literal `null` | 400 expected | Same concern as R10 in section 2 |
| CM16 | Content-Type text/plain | 415 | `REQUEST_REJECTED` (extra behaviour beyond the spec; pin whatever you chose) |
| CM17 | GET /dispatch/manifests | 405 | `REQUEST_REJECTED` ProblemReport |
| CM18 | Any 4xx or 5xx other than 400 | n/a | The body has no `violations` key (omitted when empty) |
| CM19 | Success response | 201 | Content-Type is application/json |

### GET, DELETE and unknown routes

| # | Request | Expected status | Expected body and side effects |
| --- | --- | --- | --- |
| CS1 | GET /shipments/{ref}, service returns a summary (P4) | 200 | Nine attributes only, no `parcels` key |
| CS2 | GET /shipments/0000...0000, service throws not-found (N6) | 404 | `SHIPMENT_NOT_FOUND`, detail `No shipment exists for shipmentRef 00000000-0000-4000-8000-000000000000`, path `/shipments/00000000-0000-4000-8000-000000000000` |
| CS3 | GET /shipments/{ref}/manifest, service returns bytes (P5) | 200 | Body identical to the stored bytes, carrierInternalNotes present, Content-Type application/json |
| CS4 | Same, unknown ref (N7) | 404 | ProblemReport `SHIPMENT_NOT_FOUND` |
| CS5 | GET /carriers/{id}/shipments, three summaries (P6) | 200 | JSON array in the service's order (oldest dispatchDate first) |
| CS6 | Same, no shipments | 200 | `[]`, never 404 |
| CS7 | DELETE /shipments/{ref} (P8) | 204 | Empty body; service called with that ref. Your policy removes the manifest too, so 204 not 202 |
| CS8 | DELETE unknown ref (N8) | 404 | ProblemReport `SHIPMENT_NOT_FOUND` |
| CS9 | Any query-service call throws RuntimeException | 500 | `INTERNAL_ERROR` ProblemReport |
| CS10 | GET /nope | 404 | `REQUEST_REJECTED` ProblemReport |
| CS11 | PUT /shipments/{ref} | 405 | `REQUEST_REJECTED` ProblemReport |
| CS12 | GET /shipments/not-a-uuid | 404 | Treated as an unknown reference, not a 400; the spec only defines unknown ref → 404 |
| CS13 | The controller never calls anything but the service | n/a | Verify the controllers have no other collaborators (no tariff client, S3 or DynamoDB) — Appendix G |

### ProblemReportAdvice on its own

Call each handler path via MockMvc with a throwing mock, and assert that the mapping is exactly: ManifestValidationException → 400 `VALIDATION_FAILED`; MismatchedInputException → 400 `VALIDATION_FAILED`; any other JsonProcessingException → 400 `MALFORMED_MANIFEST`; DuplicateManifestException → 409 `DUPLICATE_MANIFEST`; ShipmentNotFoundException → 404 `SHIPMENT_NOT_FOUND`; Spring routing errors → their own status with `REQUEST_REJECTED`; anything else → 500 `INTERNAL_ERROR`. This table mirrors the errorCode table in §2.2 and Appendix E.

## 7. Repositories and the archive

Appendix F allows fakes, LocalStack or test containers. The most reliable route that needs no Docker is two layers: one shared contract suite run against the in-memory fakes (so the fakes themselves are trustworthy, since the integration tests use them), and unit tests of the S3 and DynamoDB classes with the AWS clients mocked. LocalStack is an optional third layer.

### Shared contract: ShipmentRepository (run against every implementation)

| # | Case | Expected |
| --- | --- | --- |
| RP1 | put then get | Item equal in all nine fields (BigDecimal 16.99, Instant, LocalDate survive) |
| RP2 | get unknown ref | Optional.empty |
| RP3 | manifestExists | false before put, true after, false for a different manifestNo |
| RP4 | listByCarrier ordering | Insert dispatch dates 2026-11-22, 2026-11-20, 2026-11-21; result is 20, 21, 22 (oldest first) |
| RP5 | listByCarrier filtering | Two carriers: each listing contains only its own shipments; unknown carrier gives an empty list |
| RP6 | Same dispatchDate twice | Both returned (no ordering assumption between them) |
| RP7 | remove | get empty, manifestExists false, absent from listByCarrier |
| RP8 | remove unknown ref | No error |
| RP9 | put same shipmentRef twice | The second overwrites (PutItem semantics) |
| RP10 | Many items for one carrier (e.g. 250) | All returned; this is the pagination requirement (Appendix D) |

### Shared contract: ManifestArchive

| # | Case | Expected |
| --- | --- | --- |
| AR1 | archive then fetch | Identical bytes: unknown fields, non-ASCII characters, odd whitespace, trailing newline all preserved |
| AR2 | fetch unknown key | Optional.empty |
| AR3 | remove then fetch | Optional.empty; removing a missing key is not an error (interface contract) |
| AR4 | archive same key twice | The later bytes win |
| AR5 | Defensive copies (in-memory fake) | Changing the input array after archive, or the fetched array, does not alter what is stored |
| AR6 | Empty byte array | Stored and fetched as empty, not as "missing" |
| AR7 | ManifestKeys.keyFor | Returns `manifests/{carrierId}/{shipmentRef}.json`; with the spec's example ids it equals `manifests/9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b/1f2e3d4c-5b6a-4789-8abc-def012345678.json` |

### S3ManifestArchive with a mocked S3Client

Build it with a non-default bucket name so a hard-coded bucket is caught.

| # | Case | Expected |
| --- | --- | --- |
| S3-1 | archive | One putObject; request bucket is the configured bucket, key is the given key, contentType `application/json`; request body bytes equal the input verbatim |
| S3-2 | fetch an existing object | Optional with the same bytes; getObject request has the configured bucket and the given key |
| S3-3 | fetch when S3 throws NoSuchKeyException | Optional.empty (this becomes the 404) |
| S3-4 | fetch when S3 throws another error (access denied, 500) | Exception propagates; it is not disguised as "not found" |
| S3-5 | remove | One deleteObject with the configured bucket and key |
| S3-6 | remove when S3 throws | Propagates, so the service can decide (policy in section 4) |
| S3-7 | Never provisions | No bucket-creation or bucket-head calls on the client (Appendix A.1, G) |

### DynamoShipmentRepository with a mocked DynamoDbClient

Again use a non-default table name. Capture the request objects and inspect them.

| # | Case | Expected |
| --- | --- | --- |
| DY-1 | put | One PutItem to the configured table; exactly nine attributes: shipmentRef, manifestNo, carrierId, dispatchDate, registeredAt, state, manifestKey as S, and parcelCount, totalCharge as N |
| DY-2 | put values | dispatchDate `2026-11-20`, registeredAt `2026-11-20T09:15:00Z`, state `REGISTERED`, parcelCount `2`, totalCharge `16.99` |
| DY-3 | Number rules (Appendix D) | A BigDecimal written in scientific notation (1.699E+1) is stored as `16.99`; zero and large values (1000000.00) never appear as E-notation |
| DY-4 | get | GetItem with the table and key `{shipmentRef: S}`; a full response maps to a ShipmentItem with totalCharge equal to 16.99 and parcelCount an int |
| DY-5 | get with an empty response | Optional.empty |
| DY-6 | Round trip | Feed the captured put item back as a get response; the result equals the original ShipmentItem |
| DY-7 | manifestExists true | Query on index `manifest-index`, key condition on manifestNo, value S manifestNo; response count 1 gives true |
| DY-8 | manifestExists false | Response count 0 gives false |
| DY-9 | listByCarrier request | Query on index `carrier-dispatch-index`, key condition on carrierId, ascending order (scanIndexForward true) |
| DY-10 | listByCarrier pagination | Two pages linked by a last-evaluated key return all items, in the order the pages deliver them |
| DY-11 | listByCarrier empty | Empty list |
| DY-12 | remove | One DeleteItem with the table and key `{shipmentRef: S}` |
| DY-13 | Never Scan | After exercising all five methods, the client's scan was never called (§4.2, Appendix G) |
| DY-14 | SDK failure | A throwing putItem propagates; the registration clean-up depends on this |

Mocking note for DY-9 to DY-10: `queryPaginator` is a default method on the DynamoDbClient interface, so a plain Mockito mock returns null for it. Either stub `queryPaginator` to return an iterable built over your mocked client, or use a partial mock that calls real default methods, or cover pagination with LocalStack instead.

Cleanup spotted while reading: `DynamoShipmentRepository` imports `javax.print.DocFlavor`, which is unused and should be deleted.

### Optional: LocalStack

If you add real S3 and DynamoDB tests against the Compose stack, make them opt-in (skipped unless an environment variable or Docker is present). Appendix C.1 starts with `mvn clean package`, which runs the test phase, so a Docker-dependent or failing test would break the build step.

## 8. Integration and configuration tests

Appendix F wants at least one register-then-retrieve test that asserts both the archived manifest and the shipment item. Run the whole application in-process with `@SpringBootTest`, `@AutoConfigureMockMvc`, the `inmemory` profile and `tariff-service.mode=simulation`, so no Docker and no real tariff service is involved. Autowire the in-memory ManifestArchive and ShipmentRepository so the tests can look at what was actually stored, and wrap them (and the TariffClient) with `@MockitoSpyBean` so "nothing was written" can be verified.

Gotcha: the simulation client knows TRF-1 to TRF-500, so use **TRF-501** (not TRF-350) as the unknown code here.

### End-to-end scenarios (mirror Appendix B)

| # | Scenario | Assertions |
| --- | --- | --- |
| I1 | P2: POST the Appendix C manifest | 201; both parcels RATED with charges 8.25 and 8.74; totalCharge 16.99; parcelCount 2; state REGISTERED |
| I2 | P3: side effects of I1 | Archive holds an object at the record's manifestKey whose bytes equal the request body exactly (carrierInternalNotes present); the key is `manifests/{carrierId}/{shipmentRef}.json`; the repository holds an item with matching manifestNo, carrierId, dispatchDate, state, parcelCount 2, totalCharge 16.99, and the same manifestKey |
| I3 | P4: GET the shipment | 200; equals the P2 response minus `parcels` |
| I4 | P5: GET the manifest | 200; body bytes equal the original request, carrierInternalNotes present |
| I5 | P6: GET the carrier's shipments | 200; array contains the shipment |
| I6 | I5 with several shipments registered out of order (dispatch dates 22nd, 20th, 21st) | Listed 20th, 21st, 22nd |
| I7 | P7: TRF-1 plus TRF-501 | 201; second parcel UNRATED with null tariff fields and charge; parcelCount 2; totalCharge 8.25; stored item agrees |
| I8 | P8 and P9: DELETE then GET | 204 (item and archived object both gone, per your policy), then 404 ProblemReport `SHIPMENT_NOT_FOUND` |
| I9 | N1 to N5: each invalid POST | 400 with the right errorCode; the archive spy never saw `archive` and the repository spy never saw `put`; the tariff client was never called |
| I10 | N6 to N8 | 404 ProblemReport for GET shipment, GET manifest and DELETE on `00000000-0000-4000-8000-000000000000` |
| I11 | N9: POST P7's manifestNo again | 409 `DUPLICATE_MANIFEST`; no second archive or put; the carrier still lists one shipment; the tariff client was not called |
| I12 | Duplicate across carriers | Same manifestNo, different carrierId: 409 (the spec says manifest numbers are always unique) |
| I13 | Failed registration cleans up | Make the repository spy throw on `put`; response is 500 `INTERNAL_ERROR`; the archive object that was written is gone again (fetch is empty) and no item exists (§4.0) |
| I14 | P1: GET /actuator/health | 200 and a body that is exactly `{"status":"UP"}` (no details, as the marker polls for it) |
| I15 | Unknown fields everywhere | Extra fields at top level, inside carrier and inside a parcel all survive in the archived bytes |
| I16 | Non-ASCII text | Accented characters in carrier name and notes survive unchanged |
| I17 | Large manifest | 100 parcels registers with parcelCount 100 and a correct total |
| I18 | Two different manifests | Different shipmentRefs, both listed, both retrievable |

### Configuration and profiles

These guard Appendix A.2, A.3 and G ("no hard-coded hosts, paths or credentials"). Use `ApplicationContextRunner` or small `@SpringBootTest` classes with property overrides; none of them needs a network because the AWS clients and RestClient build lazily.

| # | Setting | Assertion |
| --- | --- | --- |
| CF1 | `tariff-service.mode=simulation` | SimulationTariffClient is the TariffClient bean; no RestTariffClient |
| CF2 | `tariff-service.mode=rest` and mode absent | RestTariffClient is the bean (default), no SimulationTariffClient |
| CF3 | Profile `inmemory` | In-memory repository and archive beans; no S3Client or DynamoDbClient |
| CF4 | Profile `marker` (the grading profile) | S3ManifestArchive, DynamoShipmentRepository, S3Client and DynamoDbClient exist; the in-memory classes do not |
| CF5 | `MANIFEST_ARCHIVE_BUCKET` and `SHIPMENT_TABLE` set | DispatchProperties carries those exact values; with them unset, the defaults from application.yml |
| CF6 | `AWS_ENDPOINT`, `AWS_REGION`, credentials set | DispatchProperties.Aws carries them; the S3Client and DynamoDbClient report that endpoint override and region |
| CF7 | `TARIFF_SERVICE_URL` set to `http://host.docker.internal:8082` | TariffServiceProperties.url equals it; timeoutMs defaults to 2000 and honours an override |
| CF8 | `SERVER_PORT` set | `server.port` resolves to it; default 8080 |
| CF9 | ClockConfig | The Clock bean is a UTC clock |
| CF10 | Context loads | The application context starts under each combination above |

## 9. Traceability and completion checklist

Every request the marker sends (Appendix B, 50 points) is covered by at least one unit-level and one end-to-end case below, so a green suite is good evidence for the marked part too.

### Appendix B request plan to test cases

| Marker task | Points | Covered by |
| --- | --- | --- |
| P1 health UP | 2 | I14, CF10 |
| P2 register Appendix C manifest | 5 | C1, C2, S1 to S6, CM1, I1 |
| P3 S3 object and DynamoDB item | 5 | S5, S6, S3-1, DY-1 to DY-3, I2 |
| P4 GET by reference | 3 | Q1, CS1, I3 |
| P5 GET manifest | 3 | Q7, CS3, I4, AR1 |
| P6 GET by carrier, oldest first | 4 | Q4, CS5, RP4, DY-9, I5, I6 |
| P7 unknown tariff, UNRATED | 5 | M3, U1 to U5, T5 to T8, CM2, I7 |
| P8 DELETE | 3 | Q10, Q12, CS7, I8 |
| P9 GET after delete is 404 | 3 | Q2, Q14, CS2, I8 |
| N1 malformed JSON | 3 | R3, CM4, I9 |
| N2 missing carrierId | 1 | V3, CM5, I9 |
| N3 invalid email | 1 | V4, CM6, I9 |
| N4 empty parcels | 1 | V7, CM7, I9 |
| N5 weightKg 0 or negative | 1 | V10, CM8, I9 |
| N6 unknown GET | 2 | Q2, CS2, I10 |
| N7 unknown manifest GET | 2 | Q8, CS4, I10 |
| N8 unknown DELETE | 2 | Q11, CS8, I10 |
| N9 duplicate manifestNo | 4 | D1 to D4, CM12, I11, I12 |
| Not marked but required by §4.0 | n/a | F1 to F6, S3-7, DY-13, I13 |

### Gaps your code will probably show

Found by reading the source against the spec, not by running anything; each one should be confirmed (or disproved) by the case named.

| # | Finding | Exposed by | Spec |
| --- | --- | --- | --- |
| 1 | ChargeCalculator does not round to 2 decimals half-up | C1, C3 to C6, U6, I1 | §3.3 |
| 2 | A successful delete is not logged | Q15 | Appendix E |
| 3 | Empty request body probably returns 500 instead of 400 | CM14 | §1, Appendix E |
| 4 | A body that is the JSON literal `null` reaches the validator and likely returns 500 | R10, CM15 | §1 |
| 5 | SimulationTariffClient throws on a huge numeric code such as TRF-99999999999 | SIM9 | §3.2 |
| 6 | A 200 tariff response missing fee fields becomes a Tariff with nulls, then fails in pricing | T14 | §3.4 |
| 7 | Unused `javax.print.DocFlavor` import in DynamoShipmentRepository | Code review | Tidy-up |

### Delivery notes

- Appendix C.1 starts with `mvn clean package`, which runs the test phase. A failing or Docker-dependent test breaks that step and the image build, so get the suite green (and Docker-free) before the dry run.
- Tests must never call the real tariff service; every case above uses simulation mode, a mocked client or a mock HTTP server.
- Write the cases yourself: the coursework's Use of AI box requires the code you submit to be your own work.

### Completion checklist

- [ ] ChargeCalculator: C1 to C12 (including the half-up boundaries)
- [ ] ManifestMapper: M1 to M8
- [ ] ManifestReader parsing and validation: R1 to R11, V1 to V14
- [ ] ShipmentRegistrationService: S1 to S11, U1 to U7, D1 to D4, F1 to F6, ordering
- [ ] ShipmentQueryService: Q1 to Q15
- [ ] RestTariffClient: T1 to T17 (200, 404, 5xx, timeout, bad bodies)
- [ ] SimulationTariffClient: SIM1 to SIM14
- [ ] Controllers and ProblemReportAdvice: CM1 to CM19, CS1 to CS13
- [ ] Repository contract suite on both in-memory fakes: RP1 to RP10, AR1 to AR7
- [ ] S3ManifestArchive and DynamoShipmentRepository with mocked clients: S3-1 to S3-7, DY-1 to DY-14
- [ ] Integration scenarios: I1 to I18
- [ ] Configuration and profile tests: CF1 to CF10
- [ ] `mvn clean package` passes with the `@Disabled` markers removed and no Docker needed
- [ ] Appendix C.1 dry run (`./dry_run.sh`) still completes with the tests in place
