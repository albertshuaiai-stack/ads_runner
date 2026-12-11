package com.admire.cars.runner.repository;

import com.admire.cars.runner.entity.AdsClickTrack;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface AdsClickTrackRepository extends JpaRepository<AdsClickTrack, Long> {

    Optional<AdsClickTrack> findByClickId(String clickId);

    List<AdsClickTrack> findByAdsOwnerOrderByIdDesc(String adsOwner);

    List<AdsClickTrack> findByAdsOwnerAndNormalAdsIdOrderByIdDesc(String adsOwner, Long normalAdsId);

    // owner 为 null 表示不过滤(admin All owners) / null owner means no filter
    @Query("""
            select c from AdsClickTrack c
            where (:adsOwner is null or c.adsOwner = :adsOwner)
            order by c.id desc
            """)
    List<AdsClickTrack> findRecent(@Param("adsOwner") String adsOwner, Pageable pageable);

    List<AdsClickTrack> findByShiftLinkId(Long shiftLinkId);

    List<AdsClickTrack> findByClickIdIn(Collection<String> clickIds);

    // 已被启用过的链对应的点击ID; 换链只用最新的链, 中间被跳过的链不会启用。
    // 启用时 TrackReportService 一定写 ACTIVATED_AT, 081 之前的数据已由 changelog 085 回填, 不再逐行查 ShiftLink
    // Click ids whose link has been activated; activation always writes ACTIVATED_AT and older rows were backfilled
    // by changelog 085, so ShiftLink is no longer probed per row
    @Query("""
            select c from AdsClickTrack c
            where (:adsOwner is null or c.adsOwner = :adsOwner)
              and c.activatedAt is not null
            order by c.id desc
            """)
    List<AdsClickTrack> findReached(@Param("adsOwner") String adsOwner, Pageable pageable);

    @Query("""
            select c.normalAdsId, count(c), coalesce(sum(c.clickCount), 0)
            from AdsClickTrack c
            where (:adsOwner is null or c.adsOwner = :adsOwner)
            group by c.normalAdsId
            """)
    List<Object[]> aggregateByOwner(@Param("adsOwner") String adsOwner);

    @Query("""
            select count(c) from AdsClickTrack c
            where (:adsOwner is null or c.adsOwner = :adsOwner)
            """)
    long countByOwner(@Param("adsOwner") String adsOwner);
}
