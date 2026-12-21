package com.matching.server.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Entity
@Table(name = "profiles")
public class Profile {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false, unique = true)
    private User user;

    @Column(nullable = false, length = 80)
    private String displayName;

    @Column(nullable = false)
    private Integer age;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Gender gender = Gender.OTHER;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Gender interestedIn = Gender.ALL;

    @Column(length = 500)
    private String bio;

    /**
     * Danh sách sở thích ngăn cách bởi dấu phẩy, ví dụ: "Music,Travel,Coding,Coffee,Game"
     */
    @Column(length = 300)
    private String interests;

    @Column(length = 300)
    private String avatarUrl;

    /**
     * Danh sách URL ảnh phụ của hồ sơ, phân tách bởi dấu xuống dòng (\n), tối đa 6 ảnh.
     */
    @Column(name = "photo_urls", columnDefinition = "TEXT")
    private String photoUrls;

    @Column(nullable = false)
    private LocalDateTime updatedAt = LocalDateTime.now();

    public Profile() {}

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public User getUser() { return user; }
    public void setUser(User user) { this.user = user; }

    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }

    public Integer getAge() { return age; }
    public void setAge(Integer age) { this.age = age; }

    public Gender getGender() { return gender; }
    public void setGender(Gender gender) { this.gender = gender; }

    public Gender getInterestedIn() { return interestedIn; }
    public void setInterestedIn(Gender interestedIn) { this.interestedIn = interestedIn; }

    public String getBio() { return bio; }
    public void setBio(String bio) { this.bio = bio; }

    public String getInterests() { return interests; }
    public void setInterests(String interests) { this.interests = interests; }

    public String getAvatarUrl() { return avatarUrl; }
    public void setAvatarUrl(String avatarUrl) { this.avatarUrl = avatarUrl; }

    public String getPhotoUrls() { return photoUrls; }
    public void setPhotoUrls(String photoUrls) { this.photoUrls = photoUrls; }

    @Transient
    public List<String> getPhotoUrlList() {
        Set<String> ordered = new LinkedHashSet<>();
        if (avatarUrl != null && !avatarUrl.isBlank()) {
            ordered.add(avatarUrl.trim());
        }
        if (photoUrls != null && !photoUrls.isBlank()) {
            for (String line : photoUrls.split("\\r?\\n")) {
                String clean = line.trim();
                if (!clean.isEmpty() && clean.length() <= 300) {
                    ordered.add(clean);
                    if (ordered.size() >= 6) {
                        break;
                    }
                }
            }
        }
        return new ArrayList<>(ordered);
    }

    @Transient
    public void setPhotoUrlList(List<String> urls) {
        if (urls == null || urls.isEmpty()) {
            this.photoUrls = null;
            return;
        }
        Set<String> unique = new LinkedHashSet<>();
        String primary = avatarUrl != null ? avatarUrl.trim() : "";
        for (String raw : urls) {
            if (raw == null) continue;
            String clean = raw.trim();
            if (clean.isEmpty() || clean.length() > 300) continue;
            if (!primary.isEmpty() && primary.equals(clean)) continue;
            unique.add(clean);
            if (unique.size() >= 5) {
                break;
            }
        }
        this.photoUrls = unique.isEmpty() ? null : String.join("\n", unique);
    }

    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
