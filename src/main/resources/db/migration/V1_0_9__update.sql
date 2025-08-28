ALTER TABLE vehicle
ADD COLUMN vehicle_number VARCHAR(50),
ADD COLUMN is_enable_auto_charging BOOLEAN DEFAULT FALSE,
ADD COLUMN vehicle_image LONGBLOB;
