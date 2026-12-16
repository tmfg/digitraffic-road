package fi.livi.digitraffic.tie.dao.tms;

import java.time.Instant;
import java.util.List;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.stereotype.Repository;

import fi.livi.digitraffic.tie.model.roadstation.CollectionStatus;
import fi.livi.digitraffic.tie.model.tms.TmsStation;
import jakarta.persistence.QueryHint;

@Repository
public interface TmsStationRepository extends JpaRepository<TmsStation, Long> {

    @QueryHints(@QueryHint(name="org.hibernate.fetchSize", value="1000"))
    @EntityGraph(attributePaths = {"roadStation", "roadStation.roadAddress"})
    List<TmsStation> findAll();

    @QueryHints(@QueryHint(name = "org.hibernate.fetchSize", value = "1000"))
    @EntityGraph(attributePaths = {"roadStation", "roadStation.roadAddress"})
    @Query("""
            select tms from TmsStation tms
            join tms.roadStation rs
            where rs.isPublic = true
              and (rs.obsoleteDate is null or not exists (
                  select active.id from RoadStation active
                  where active.type = rs.type
                    and active.naturalId = rs.naturalId
                    and active.obsoleteDate is null
              ))
            order by rs.naturalId
            """)
    List<TmsStation> findPublicStationsNotReplacedByActiveStation();

    @QueryHints(@QueryHint(name = "org.hibernate.fetchSize", value = "1000"))
    @EntityGraph(attributePaths = {"roadStation", "roadStation.roadAddress"})
    @Query("""
            select tms from TmsStation tms
            join tms.roadStation rs
            where rs.isPublic = true
              and rs.collectionStatus = :collectionStatus
              and (rs.obsoleteDate is null or not exists (
                  select active.id from RoadStation active
                  where active.type = rs.type
                    and active.naturalId = rs.naturalId
                    and active.obsoleteDate is null
              ))
            order by rs.naturalId
            """)
    List<TmsStation> findPublicStationsByCollectionStatusNotReplacedByActiveStation(final CollectionStatus collectionStatus);

    @QueryHints(@QueryHint(name = "org.hibernate.fetchSize", value = "1000"))
    @EntityGraph(attributePaths = {"roadStation", "roadStation.roadAddress"})
    List<TmsStation> findByRoadStationPublishableIsTrueOrderByRoadStation_NaturalId();

    @EntityGraph(attributePaths = {"roadStation", "roadStation.roadAddress"})
    TmsStation findByRoadStationPublishableIsTrueAndRoadStation_NaturalId(final long roadStationNaturalId);

    @EntityGraph(attributePaths = {"roadStation", "roadStation.roadAddress"})
    TmsStation findByLotjuId(Long lotjuId);

    @QueryHints(@QueryHint(name = "org.hibernate.fetchSize", value = "1000"))
    @Query("""
            select p.lotjuId
            from #{#entityName} p""")
    List<Long> findAllTmsStationsLotjuIds();

    @Query(value = """
            select max(src.modified) as modified
            from (select max(tms.modified) as modified
                  from tms_station tms
                  union
                  select max(rs.modified) as modified
                  from road_station rs
                  where rs.type = 'TMS_STATION'
                  union
                  select max(rss.modified) as modified
                  from road_station_sensors rss
                  where exists(select null from road_station rs
                               where rs.id = rss.road_station_id
                                 and rs.type = 'TMS_STATION')
            ) src""", nativeQuery = true)
    Instant getLastUpdated();

}
