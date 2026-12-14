package com.admire.cars.runner.repository;

import com.admire.cars.runner.entity.AdsClickHit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface AdsClickHitRepository extends JpaRepository<AdsClickHit, Long> {

    // owner 为 null 表示全部(admin) / null owner means all owners
    @Query("""
            select h from AdsClickHit h
            where (:adsOwner is null or h.adsOwner = :adsOwner)
              and h.hitTime >= :from
            """)
    List<AdsClickHit> findSince(@Param("adsOwner") String adsOwner, @Param("from") LocalDateTime from);
}
