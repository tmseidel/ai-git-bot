package org.remus.giteabot.reviewquality;

import org.remus.giteabot.reviewquality.entity.ReviewQualitySettings;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ReviewQualitySettingsRepository extends JpaRepository<ReviewQualitySettings, Long> {
}
