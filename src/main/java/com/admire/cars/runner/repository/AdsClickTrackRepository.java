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
    // Normal 链 24h 后被清理, 所以先看台账上的 ACTIVATED_AT, 旧数据再看仍存在的 ShiftLink.CLICK_BASE
    // Click ids whose link has been activated; normal links are purged after 24h, so the ledger's ACTIVATED_AT
    // is checked first and older rows fall back to a still existing ShiftLink.CLICK_BASE
    @Query("""
            select c from AdsClickTrack c
            where (:adsOwner is null or c.adsOwner = :adsOwner)
              and (c.activatedAt is not null
                   or exists (select s.id from ShiftLink s where s.id = c.shiftLinkId and s.clickBase is not null))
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
