package com.admire.cars.runner.repository;

import com.admire.cars.runner.entity.AdsSyncConfig;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface AdsSyncConfigRepository extends JpaRepository<AdsSyncConfig, Long> {

    Optional<AdsSyncConfig> findByAdsOwnerAndCampaignName(String adsOwner, String campaignName);

    List<AdsSyncConfig> findByAdsOwnerOrderByCampaignNameAsc(String adsOwner);

    List<AdsSyncConfig> findByAdsOwnerAndCampaignNameIn(String adsOwner, Collection<String> campaignNames);

    long countByAdsOwner(String adsOwner);
}
