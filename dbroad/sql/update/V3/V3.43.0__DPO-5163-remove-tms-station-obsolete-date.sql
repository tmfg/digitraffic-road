-- TMS station obsolete date is kept only in road_station, like with weather and camera stations.
-- Uniqueness of active natural ids is guaranteed by road_station_ui.
drop index if exists lam_station_uk1;

-- lam_station_uk1 also kept the TMS number (tms_station.natural_id) unique for active stations.
-- The TMS number is derived from road_station.natural_id in TmsStationService.convertToTmsNaturalId,
-- so the same rule is kept here. Keep the expression in sync with that method.
create unique index if not exists road_station_tms_number_ui
    on road_station ((case when natural_id > 23000 then natural_id - 23000 else natural_id end))
    where type = 'TMS_STATION' and obsolete_date is null;

alter table tms_station
    drop constraint if exists lam_station_uk2,
    add constraint lam_station_uk2 unique (road_station_id);

alter table tms_station
    drop column if exists obsolete_date;
