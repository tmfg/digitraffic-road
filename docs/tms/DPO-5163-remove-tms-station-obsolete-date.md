# DPO-5163 Remove TMS station obsolete date – implementation plan

Scope: this ticket fixes the TMS findings F1, F2 and F3. The other findings (F4–F12, weather and weathercam stations)
are fixed in follow-up tickets. The goal is that replacing a TMS station (old removed, new with the same natural id)
works.

## Background

`GET /api/tms/v1/stations/20031` returned HTTP 500 in production:

```
IncorrectResultSizeDataAccessException: Query did not return a unique result: 2 results were returned
  at TmsFreeFlowSpeedRepository.getTmsFreeFlowSpeedsByRoadStationNaturalId
  at TmsStationMetadataWebServiceV1.getTmsStationById
```

In Lotju the natural id (`vanhaId`) `20031` was moved from an old station to a new one:

| lotju_id | name                         | in Lotju now | road_station.obsolete_date | tms_station.obsolete_date | is_public |
|----------|------------------------------|--------------|----------------------------|---------------------------|-----------|
| 3736     | OLD_vt3_Pirkkola_Wavetronix2 | no           | 2026-08-21                 | `null` (fixed manually)   | true (fixed manually) |
| 4116     | st103_Vuosaari_Wavetronix    | yes          | `null`                     | `null`                    | true      |

Lotju metadata (`tmp/lam-asemat.xml`) contains `vanhaId` 20031 only once (lotju id 4116). Lotju id 3736 is not in
the response at all, so it was obsoleted by the "missing from Lotju" path of the metadata update.

## What happened in the update process

Timeline from the database (`tms_station` / `road_station` rows with natural id 20031):

| time             | event                                                                                           |
|------------------|-------------------------------------------------------------------------------------------------|
| 2026-08-21       | Old station 3736 disappears from Lotju → `road_station.obsolete_date` set, `tms_station.obsolete_date` stays `null` |
| 2026-08-22       | New station 4116 with `vanhaId` 20031 starts in Lotju (`alkamisPaiva`)                           |
| 08-22 → 11-02    | Every metadata update fails to insert 4116 (unique index violation, see below)                  |
| 2026-11-02 20:39 | `tms_station.obsolete_date` synced manually for 4243                                            |
| 2026-11-03 03:30 | Metadata update finally inserts 4116 (tms id 8863, road station 19417)                           |
| 03:30 → 07:41    | `GET /api/tms/v1/stations/20031` returns 500 (2 rows from free flow speed query)                 |
| 2026-11-03 07:41 | Old road station set `is_public = false` manually → 500 fixed                                   |

`TmsStationUpdater.updateTmsStationsMetadata`:

1. `RoadStationUpdateService.obsoleteRoadStationsExcludingLotjuIds` obsoletes every TMS road station whose lotju id
   is not in the Lotju response. This bulk criteria update sets only `road_station.obsolete_date`. It does **not**
   touch `tms_station.obsolete_date` and does **not** change `is_public`.
2. `TmsStationService.updateOrInsertTmsStation` inserts the new station with the same natural id.
   - `road_station_ui (natural_id, type) WHERE obsolete_date IS NULL` → OK, old road station is obsolete.
   - `tms_station.lam_station_uk1 (natural_id, CASE WHEN obsolete_date IS NULL THEN 0 ELSE id END)` → **violation**,
     because the old `tms_station.obsolete_date` was still `null`.

What overlapped:

1. **Duplicated obsolete state blocked the replacement.** `tms_station.obsolete_date` and its unique index
   `lam_station_uk1` are out of sync with `road_station`. Only some code paths sync it:
   - `TmsStationService.updateOrInsertTmsStation` → copies `road_station.obsolete_date` ✅
   - `TmsStationService.updateStationToObsoleteWithLotjuId` (`TmsStation.makeObsolete()`) ✅
   - `RoadStationUpdateService.obsoleteRoadStationsExcludingLotjuIds` (bulk) ❌
   - `RoadStationUpdateService.updateRoadStation` (status update job) ❌

   `updateTmsStationsMetadata` has no per-station error handling, so the exception also aborted the loop: stations
   after 4116 in the Lotju response were not updated during that period either. Check the metadata job error logs
   from 2026-08-22 onwards.
2. **Wrong read filter caused the 500 after the insert succeeded.** `TmsFreeFlowSpeedRepository` filtered with
   `rs.is_public = true` instead of `rs.publishable = true`. Both stations were `is_public = true`, so the single
   result query returned 2 rows.

Removing `tms_station.obsolete_date` and `lam_station_uk1` fixes (1). The `publishable` filter fixes (2).

`road_station.publishable` is maintained by trigger `update_road_station_publishable_t`:
`obsolete_date IS NULL AND collection_status <> 'REMOVED_PERMANENTLY' AND is_public`.

## Production fix

`tms_station.obsolete_date` sync (done, 1 row, tms id 4243):

```sql
update tms_station tms
set obsolete_date = rs.obsolete_date
from road_station rs
where rs.id = tms.road_station_id
  and rs.obsolete_date is not null
  and tms.obsolete_date is null;
```

Immediate fix for the 500 error before the code fix is deployed. Sets `is_public = false` for obsolete TMS road
stations that have an active station with the same natural id (expected 1 row):

```sql
begin;
update road_station rs
set is_public = false
where rs.type = 'TMS_STATION'
  and rs.obsolete_date is not null
  and rs.is_public = true
  and exists (select 1 from road_station a
              where a.type = rs.type
                and a.natural_id = rs.natural_id
                and a.obsolete_date is null);
-- check row count, then
commit;
```

## Findings

F1, F2, F3, F5 and F6 are fixed in this ticket. The remaining findings are follow-ups.

| #  | Station type | Finding                                                                                                   | Effect                                         |
|----|--------------|-----------------------------------------------------------------------------------------------------------|------------------------------------------------|
| F1 | TMS          | `tms_station.obsolete_date` duplicates `road_station.obsolete_date`, bulk obsolete paths don't sync it     | Replacing station insert blocked by `lam_station_uk1` for 2.5 months |
| F2 | TMS          | `TmsFreeFlowSpeedRepository` filters `is_public` instead of `publishable`                                  | `GET /api/tms/v1/stations/{id}` 500            |
| F3 | TMS          | `TmsStation.makeObsolete()` NPE when `obsoleteDate` was `null` (`prevValue.equals`)                        | Delete message for such a station fails        |
| F4 | TMS, weather | Metadata update has no per-station error handling (camera already has it, see F12)                         | One failing station aborts the whole run       |
| F12 | Camera      | `CameraStationUpdater.updateCameras` upserts cameras first and obsoletes missing presets / road stations only afterwards | Old camera stays active while the replacement with the same natural id is inserted → `road_station_ui` violation |
| F5 | Weather      | `findByRoadStationIsPublicIsTrueAndRoadStation_NaturalId` single result with `is_public` (fixed)            | `GET /api/weather/v1/stations/{id}` 500 after replacement |
| F6 | TMS, weather | List queries `findByRoadStationIsPublicIsTrue*` (state ALL / REMOVED) return replaced obsolete stations (fixed) | Duplicate natural ids in station lists         |
| F7 | Camera       | Obsolete state in `road_station` and `camera_preset`, synced only by some paths                           | Inconsistent state possible                    |
| F8 | Camera       | `camera_preset_lotju_id_ui (id) WHERE obsolete_date IS NULL` is on the primary key                         | No uniqueness for active presets               |
| F9 | Camera       | `CameraPresetRepository.findByPresetId` single result, `preset_id` not unique (91 duplicates in test db)   | `NonUniqueResultException` if used             |
| F10 | Camera      | Preset history keyed by preset id                                                                         | Old camera history may show as new camera history |
| F11 | All         | Raw SQL / other queries joining `road_station` may use `is_public` or no obsolete filter                   | Same as F2 / F5                                |

## Implementation steps

### 1. TMS free flow speed query (F2, done in this branch)

- `TmsFreeFlowSpeedRepository`: `rs.is_public = true` → `rs.publishable = true`.
- Test `TmsFreeFlowSpeedRepositoryTest.getTmsFreeFlowSpeedsByRoadStationNaturalIdIgnoresObsoleteStationWithSameNaturalId`.

### 2. Remove `obsolete_date` from `TmsStation` (F1, F3, done in this branch)

- `TmsStation`: remove `obsoleteDate` field, `getObsoleteDate()`, `setObsoleteDate()`.
- `TmsStation.makeObsolete()`: `return roadStation.makeObsolete();` (same as `WeatherStation`). Fixes the NPE.
  Keeps the old guard for a missing road station: logs an error and returns `false` instead of throwing.
- `TmsStationService.updateTmsStationAttributes`: remove `to.setObsoleteDate(...)`.
- Everything that needs TMS obsolete status uses `getRoadStation().isObsolete()` / `road_station.publishable`.
- Check `ToStringHelper`, DTO converters, tests and `TestUtils.generateDummyTmsStation`.

### 3. TMS database migration (F1, done in this branch)

New Flyway migration `dbroad/sql/update/V3/V3.43.0__DPO-5163-remove-tms-station-obsolete-date.sql`:

- Drop unique index `lam_station_uk1`. Uniqueness of active natural ids is guaranteed by
  `road_station_ui (natural_id, type) WHERE obsolete_date IS NULL`.
- `lam_station_uk1` also kept the TMS number (`tms_station.natural_id`, shown as `tmsNumber` in the API) unique.
  The TMS number is derived from `road_station.natural_id` (`TmsStationService.convertToTmsNaturalId`: numbers over
  23000 minus 23000), so for example 1001 and 24001 give the same TMS number. `road_station_ui` does not cover this,
  so add unique index `road_station_tms_number_ui` on `road_station` with the same expression for active
  `TMS_STATION` rows. A new active station with a TMS number already in use is rejected like before.
- Drop unique constraint `lam_station_uk2 (road_station_id, obsolete_date)` and add `UNIQUE (road_station_id)`.
- Drop column `tms_station.obsolete_date`.
- No views, functions or triggers (`afterMigrate__*`) reference the column.
- `dbroad/DATABASE.md`, `DATABASE.mermaid` and `DATABASE.svg` regenerated with `dbroad/generate-erd.sh`.
- Before migrating, verify in production:

  ```sql
  select road_station_id, count(*) from tms_station group by road_station_id having count(*) > 1;
  -- active TMS stations with the same TMS number, must be empty for road_station_tms_number_ui
  select case when station.natural_id > 23000 then station.natural_id - 23000 else station.natural_id end as tms_number,
         count(*)
  from road_station station
  where station.type = 'TMS_STATION' and station.obsolete_date is null
  group by tms_number
  having count(*) > 1;
  ```

- `tms_station.natural_id` duplicates `road_station.natural_id` → follow-up ticket.

### 4. Weather station lookup and replacement-aware station lists (F5, F6, done in this branch)

- Weather station lookup by natural id uses the existing `publishable` repository query, so an obsolete station
  does not cause a non-unique result when it has an active replacement.
- TMS and weather station lists with state `ALL` or `REMOVED` omit obsolete stations that have an active station
  with the same type and natural id. Removed stations without a replacement remain listed.
- Tests cover lookup by id and both list states for same-id replacements.

### Per-station error handling in metadata updates (F4, follow-up)

- `TmsStationUpdater.updateTmsStationsMetadata` / `updateTmsStationsStatuses`
- `WeatherStationUpdater` (metadata and status update)
- Catch exception per station, log error with lotju id, natural id and name, continue with next station.
  Each station must run in its own transaction so that one failure does not roll back the others.
- Camera already catches failures per camera (`CameraStationUpdater.updateCameras` and `updateCameraStationsStatuses`),
  continues and throws an aggregate error afterwards. No change needed for F4 unless a specific gap is found.
- Order: obsolete missing stations **before** upserting stations from Lotju. TMS and weather already do this.
  **Camera does the opposite** (F12): `updateCameras()` upserts first and obsoletes presets and road stations
  afterwards (`obsoleteCameraPresetsExcludingCameraLotjuIds`, `obsoleteCameraRoadStationsWithoutPublishablePresets`).
  Move the obsolete phase before the upsert loop so that an old camera does not block a replacement with the same
  natural id. Note that presets restored by the upsert must be un-obsoleted again, and a camera road station is
  obsoleted only when it has no publishable presets, so check this ordering with the replacement test.

### 5. Weather station single result query (F5, follow-up)

- `WeatherStationMetadataWebServiceV1.getWeatherStationById`: use
  `findByRoadStation_NaturalIdAndRoadStationPublishableIsTrue` (exists) instead of
  `findByRoadStationIsPublicIsTrueAndRoadStation_NaturalId`.
- Remove `findByRoadStationIsPublicIsTrueAndRoadStation_NaturalId`.
- Return 404 for an obsolete weather station, including an obsolete station that is still marked `is_public`.
  This matches the list API, which does not expose obsolete stations, and prevents a direct-by-id endpoint from
  returning an entity that is not available in the list.

### 6. Station list queries with state ALL / REMOVED (F6, follow-up)

- `TmsStationMetadataWebServiceV1` and `WeatherStationMetadataWebServiceV1`:
  `findByRoadStationIsPublicIsTrueOrderByRoadStation_NaturalId` and
  `findByRoadStationIsPublicIsTrueAndRoadStationCollectionStatusIsOrderByRoadStation_NaturalId`.
- Exclude obsolete stations that have been replaced by an active station with the same natural id, e.g.

  ```sql
  and not (rs.obsolete_date is not null
           and exists (select 1 from road_station a
                       where a.type = rs.type and a.natural_id = rs.natural_id and a.obsolete_date is null))
  ```

- Removed stations without a replacement are still listed as today.

### 7. Weathercam (F7, F8, F9, F10, F12, follow-up)

- **F7:** Obsoleting a camera road station must obsolete its presets, and obsoleting all presets of a camera must
  obsolete the road station, in all paths:
  - `CameraPresetService.obsoleteCameraPresetsExcludingCameraLotjuIds` (bulk, presets only)
  - `CameraPresetRepository.obsoleteCameraRoadStationsWithoutPublishablePresets` (road station only)
  - `CameraPresetService.obsoleteCameraStationWithLotjuId` / `obsoleteCameraPresetWithLotjuId` (messages)
  - `CameraStationUpdateService.updateOrInsertRoadStationAndPresets` (DPO-567, DPO-681 obsolete + restore)
  - `camera_preset.obsolete_date` stays (preset level state).
- **F8:** Migration: replace `camera_preset_lotju_id_ui` with
  `UNIQUE (lotju_id) WHERE obsolete_date IS NULL` and `UNIQUE (preset_id) WHERE obsolete_date IS NULL`.
  Verify in production first (queries below).
- **F9:** Remove `CameraPresetRepository.findByPresetId` and `CameraPresetService.findCameraPresetByPresetId`, or change
  to `findByPresetIdAndObsoleteDateIsNull`. Update `CameraPresetHistoryServiceTest`.
- **F10:** History from an obsolete camera/preset must **not** be returned as history for a replacement camera/preset,
  even when the external camera or preset id is reused. The history rows already contain `camera_preset_id`, so the
  implementation should resolve the current publishable `camera_preset` row and restrict history queries to that
  row (or otherwise introduce an explicit generation relationship). This is a moderate query and test change, not a
  database redesign, but it affects all camera- and preset-history endpoints.

### 8. Audit remaining queries (F11, follow-up)

- grep `is_public`, `isPublic`, `IsPublicIsTrue`, `road_station` joins in `src/main/java/**/dao` and raw SQL.
- Every query by natural id must filter `publishable` (or `obsolete_date IS NULL`) and return at most one row.
- Sensor values (`SensorValueRepository`, `RoadStationSensorValueDtoRepository`) by natural id.

### 9. Production fix before deployment

1. Run the checks in [Production checks](#production-checks).
2. For any duplicates, set `is_public = false` for the obsolete duplicate (SQL in [Production fix](#production-fix)).

### 10. Deployment order

Run the install with `db-install=true`. Only then does `install.yml` stop the web and daemon services, run Flyway and
then start the new version, so the old version never runs against the migrated database. Code and migration can be
deployed in the same release.

With the default `db-install=false`, Flyway does not run. The new code would run with `lam_station_uk1` still in place
and without updating `tms_station.obsolete_date`, so a new station with the same natural id would still be blocked.

## Station replacement per station type

The replacement scenario (old station removed, new station with the same natural id) must work for TMS, weather and
weathercam stations. All use `road_station` and `RoadStationUpdateService.obsoleteRoadStationsExcludingLotjuIds`.

### Weather stations

- `weather_station` has **no** `obsolete_date` column and no extra unique index → insert of the replacing station is
  not blocked (only `road_station_ui`, which ignores obsolete rows).
- Obsoleting: bulk `obsoleteRoadStationsExcludingLotjuIds(WEATHER_STATION, ...)`,
  `WeatherStationService.updateStationToObsoleteWithLotjuId` → `WeatherStation.makeObsolete()` (delegates to
  `RoadStation`), `AbstractWeatherStationAttributeUpdater` (`POISTETTU_PYSYVASTI`).
- Read side has the same 500 risk as TMS (F5) and list duplicates (F6).

### Weathercam stations

- Camera station = `road_station` (`CAMERA_STATION`, natural id from camera id e.g. `C01502`) + `camera_preset` rows.
- Unique indexes: only `road_station_ui`. No uniqueness for active `preset_id` / `lotju_id` (F8).
- Read queries in `CameraPresetRepository` use `rs.obsolete_date IS NULL` / `publishable` → OK.

### State in test db (2026-11-03)

- No duplicated public natural ids for `WEATHER_STATION` / `CAMERA_STATION`.
- No active presets on obsolete camera road stations, no active `preset_id` duplicates, no camera id with active
  presets on two road stations.

## Production checks

```sql
-- public duplicates by natural id (all station types)
select rs.type, rs.natural_id, count(*) from road_station rs
where rs.is_public group by 1, 2 having count(*) > 1;
-- tms_station out of sync with road_station
select count(*) from tms_station tms join road_station rs on rs.id = tms.road_station_id
where rs.obsolete_date is not null and tms.obsolete_date is null;
-- tms_station road_station_id unique (before migration)
select road_station_id, count(*) from tms_station group by road_station_id having count(*) > 1;
-- active TMS stations with the same TMS number (before migration, see road_station_tms_number_ui)
select case when station.natural_id > 23000 then station.natural_id - 23000 else station.natural_id end as tms_number,
       count(*)
from road_station station
where station.type = 'TMS_STATION' and station.obsolete_date is null
group by tms_number
having count(*) > 1;
-- active presets on obsolete camera road station
select count(*) from camera_preset cp join road_station rs on rs.id = cp.road_station_id
where rs.obsolete_date is not null and cp.obsolete_date is null;
-- active preset id / lotju id duplicates (before F8 migration)
select preset_id, count(*) from camera_preset where obsolete_date is null group by 1 having count(*) > 1;
select lotju_id, count(*) from camera_preset where obsolete_date is null group by 1 having count(*) > 1;
```

## Tests

### Metadata update: old station removed, new station with same natural id replaces it

The whole update process (`TmsStationUpdater.updateTmsStations` with mocked Lotju client) must work in these cases.
After each case verify: old is obsolete and not publishable, new is publishable, no unique constraint violation,
`GET /api/tms/v1/stations/{naturalId}`, free flow speeds, sensor constants and sensor values return only the new
station, and old station data is not attached to the new station.

- [x] **Old disappears from Lotju, new appears in the same run** (the production case,
      `TmsStationUpdaterIntegrationTest`). `TmsStationUpdater`
      obsoletes before upsert — the order must be kept.
- [ ] **Old disappears in one run, new appears in a later run.**
- [ ] **Old is `POISTETTU_PYSYVASTI` in Lotju and new has the same `vanhaId`** in the same response. Test both
      element orders (old first / new first).
- [ ] **Old obsoleted via delete message** (`updateTmsStationAndSensors(lotjuId, DELETE)`), then new inserted.
- [ ] **New station first has a different `vanhaId`** and is later updated to the old natural id.
- [ ] **Status update job** (`updateTmsStationsStatuses`) runs after replacement without errors.
- [ ] Sensor and sensor constant updates for the new station work (`TmsStationSensorConstantUpdater`,
      `RoadStationSensorService`).

### Edge cases

- [x] **Old station obsoleted only in `road_station`** (bulk path, like production) and new station with the same
      natural id inserted → must not fail. This is the regression test for the actual production bug.
- [ ] F4: one failing station must not abort the whole metadata/status update (TMS, weather) and the other
      stations are committed. Camera: keep an existing-behaviour test.
- [ ] F12: camera replaced by a new camera with the same natural id in one Lotju response → obsolete phase runs before
      the upsert and the insert succeeds.
- [ ] **Old station comes back** (un-obsoleted in Lotju) while the new one is active → `road_station_ui` violation.
      Define expected behaviour (e.g. log error and skip the station, don't fail the whole run) and test it.
- [ ] Two active stations with the same `vanhaId` in one Lotju response → same as above.
- [x] New active TMS station with a different road station number but the same TMS number (1001 and 24001) is
      rejected by `road_station_tms_number_ui` (`TmsStationUpdaterIntegrationTest`).
- [x] `TmsStation.makeObsolete()` on an **already obsolete road station whose `tms_station.obsolete_date` is still
      `null`** (bulk update path): `roadStation.makeObsolete()` returns false and `prevValue.equals(...)` throws NPE.
      A never obsoleted station does not reproduce the NPE (`changed` short-circuits).
- [x] `TmsStation.makeObsolete()` with a missing road station logs an error and returns `false` (`TmsStationTest`).

### Repository / API

- [x] F6: TMS and weather station lists (state ALL / REMOVED) don't contain a replaced obsolete station; removed
      stations without replacement are still listed.
- [ ] F11: every query by natural id returns the active station when an obsolete one with the same id exists.

- [x] Free flow speeds by natural id ignore an obsolete station with the same natural id.
- [ ] Free flow speeds ignore non-public and `REMOVED_PERMANENTLY` stations.
- [ ] `GET /api/tms/v1/stations/{id}` returns 200 when an obsolete station with the same natural id exists.
- [ ] `GET /api/tms/v1/stations` and sensor constant endpoints don't list the obsolete duplicate.

### Weather stations (same replacement scenarios as TMS)

- [ ] `WeatherStationUpdater.updateWeatherStations`: old disappears from Lotju, new with same `vanhaId` in the same run.
- [ ] Old disappears in one run, new appears in a later run.
- [ ] Old `POISTETTU_PYSYVASTI` and new with same `vanhaId` in the same response, both orders.
- [ ] Old obsoleted via delete message, then new inserted.
- [ ] After replacement `GET /api/weather/v1/stations/{id}` returns 200 with the new station.
- [ ] `GET /api/weather/v1/stations/{id}` returns 404 for an obsolete station that has no active replacement,
      even when `is_public = true`.
- [ ] Weather data (`/api/weather/v1/stations/{id}/data`) and sensor values return only the new station.
- [ ] Old station comes back while new one is active → defined behaviour, whole run not aborted.

### Weathercam stations (same replacement scenarios)

- [ ] F7: bulk preset obsoleting / road station obsoleting / messages keep `road_station` and `camera_preset` in sync.
- [ ] F8: inserting a second active preset with the same `preset_id` or `lotju_id` fails (migration constraint).
- [ ] F9: `findByPresetId` removed or returns the active preset when an obsolete one exists.
- [ ] F10: history belonging to the old camera/preset is not returned for the new camera/preset when the external id is
      reused; history for the current publishable `camera_preset_id` is returned.

- [ ] `CameraStationUpdater`: old camera disappears from Lotju, new camera with same camera id (natural id) appears
      in the same run → old road station and presets obsolete, new camera and presets publishable.
- [ ] Old disappears in one run, new appears in a later run.
- [ ] Old camera removed via delete message, then new camera inserted.
- [ ] Preset moves from old camera to new camera with the same preset id (preset lotju id changes).
- [ ] After replacement `/api/weathercam/v1/stations`, `/stations/{id}`, `/stations/{id}/data`, `/stations/data` and
      preset history return only the new camera / presets, no duplicates.
- [ ] Image update (`CameraImageUpdateManager`) for the new preset works and does not update the obsolete preset.
- [ ] Old camera comes back while new one is active → defined behaviour, whole run not aborted.

### Migration

- [x] Flyway migration runs on local `dbroad`.
- [ ] Flyway migration runs on a copy of production data.
- [x] Existing tests pass (`TmsStationMetadataUpdateJobTest`, `RoadStationStatusesUpdateJobTest`,
      `TmsFreeFlowSpeedRepositoryTest`, TMS controller tests).
