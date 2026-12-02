package com.admire.cars.runner.repository;

import com.admire.cars.runner.entity.AdsClickTrack;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface AdsClickTrackRepository extends JpaRepository<AdsClickTrack, Long>, JpaSpecificationExecutor<AdsClickTrack> {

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

    // 已被启用过的链(CLICK_BASE 非空)对应的点击ID; 换链只用最新的链, 中间被跳过的链不会启用
    // Click ids whose link has been activated; rotation always takes the newest link, skipped ones stay unused
    @Query("""
            select c from AdsClickTrack c, ShiftLink s
            where s.id = c.shiftLinkId and s.clickBase is not null
              and (:adsOwner is null or c.adsOwner = :adsOwner)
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

    @Query("""
            select count(c) from AdsClickTrack c, ShiftLink s
            where s.id = c.shiftLinkId and s.clickBase is not null
              and (:adsOwner is null or c.adsOwner = :adsOwner)
            """)
    long countReached(@Param("adsOwner") String adsOwner);

    @Query("""
            select distinct c.adsOwner from AdsClickTrack c
            where (:adsOwner is null or c.adsOwner = :adsOwner)
              and c.adsOwner is not null
            order by c.adsOwner asc
            """)
    List<String> distinctOwners(@Param("adsOwner") String adsOwner);

    @Query("""
            select distinct c.platformName from AdsClickTrack c
            where (:adsOwner is null or c.adsOwner = :adsOwner)
              and c.platformName is not null
            order by c.platformName asc
            """)
    List<String> distinctPlatforms(@Param("adsOwner") String adsOwner);

    @Query("""
            select distinct c.campainName from AdsClickTrack c
            where (:adsOwner is null or c.adsOwner = :adsOwner)
              and c.campainName is not null
            order by c.campainName asc
            """)
    List<String> distinctBrands(@Param("adsOwner") String adsOwner);
}
