package com.admire.cars.runner.repository;

import com.admire.cars.runner.entity.AdsScriptAction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface AdsScriptActionRepository extends JpaRepository<AdsScriptAction, Long> {

    // owner / status 为 null 表示不过滤 / null owner or status means no filter
    @Query("""
            select a from AdsScriptAction a
            where (:adsOwner is null or a.adsOwner = :adsOwner)
              and (:status is null or a.status = :status)
            order by a.id desc
            """)
    List<AdsScriptAction> search(@Param("adsOwner") String adsOwner, @Param("status") String status);

    List<AdsScriptAction> findByAdsOwnerAndStatusOrderByIdAsc(String adsOwner, String status);

    @Query("""
            select a from AdsScriptAction a
            where (:adsOwner is null or a.adsOwner = :adsOwner)
            """)
    List<AdsScriptAction> findByOwner(@Param("adsOwner") String adsOwner);
}
