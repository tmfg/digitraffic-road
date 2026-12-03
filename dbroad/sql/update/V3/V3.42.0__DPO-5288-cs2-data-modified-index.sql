-- /api/info/v1/update-times for /api/counting-site/v2/values
create index if not exists cs2_data_modified_i on cs2_data using btree (modified);
