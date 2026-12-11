package com.admire.cars.runner.repository;

import com.admire.cars.runner.entity.AdsNormalInfo;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface AdsNormalInfoRepository extends JpaRepository<AdsNormalInfo, Long>, JpaSpecificationExecutor<AdsNormalInfo> {
    Long countByAdsOwner(String adsOwner);

    Optional<AdsNormalInfo> findByCampainNameAndAdsOwner(String campainName, String adsOwner);

    // 同名任务可能不止一个, 用列表避免唯一结果异常 / several tasks may share a name, so return a list
    List<AdsNormalInfo> findByAdsOwnerAndCampainNameOrderByIdDesc(String adsOwner, String campainName);

    // 后台已上架的 normaltask 列表 / listed normal tasks
    List<AdsNormalInfo> findByAdsOwnerOrderByIdDesc(String adsOwner);

    List<AdsNormalInfo> findAllByOrderByIdDesc();

    // 自动任务只写自己的计数列; 整行 save 会把执行期间(代理请求十几秒)别处写入的投放标记/排名/上报累计/额度覆盖回旧值
    // The auto job writes only its own counter columns; a full-row save would overwrite the launched flag, ranks,
    // report totals and allowance written elsewhere during the slow proxy request
    @Modifying
    @Transactional
    @Query("""
            update AdsNormalInfo a
            set a.successCount = :successCount, a.failedCount = :failedCount,
                a.lastSuccessDate = :lastSuccessDate, a.countDate = :countDate, a.updateDate = :updateDate
            where a.id = :id
            """)
    int updateRunCounters(@Param("id") Long id,
                          @Param("successCount") Long successCount,
                          @Param("failedCount") Long failedCount,
                          @Param("lastSuccessDate") LocalDateTime lastSuccessDate,
                          @Param("countDate") String countDate,
                          @Param("updateDate") LocalDateTime updateDate);
}

