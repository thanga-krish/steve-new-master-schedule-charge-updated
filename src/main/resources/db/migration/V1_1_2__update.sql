ALTER TABLE rfid_card
ADD COLUMN user_mobile VARCHAR(30) AFTER user_name,
ADD COLUMN status INT AFTER user_mobile;
