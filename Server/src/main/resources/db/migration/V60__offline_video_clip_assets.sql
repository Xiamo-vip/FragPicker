-- V1 rows and bytes remain intact; V2 adds only explicit user-selected video resources.
ALTER TABLE offline_package_assets DROP CHECK ck_offline_asset,
 ADD CONSTRAINT ck_offline_asset CHECK(size_bytes BETWEEN 1 AND 16777216 AND size_bytes=OCTET_LENGTH(body)
  AND ((kind='DOCUMENT' AND content_type='application/json')
   OR (kind='FRAME' AND content_type='image/jpeg' AND size_bytes<=3145728)
   OR (kind='VIDEO_CLIP' AND content_type='video/mp4' AND size_bytes>=32)));
