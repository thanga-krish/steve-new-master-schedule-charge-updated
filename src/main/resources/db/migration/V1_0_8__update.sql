-- Create vehicle table
CREATE TABLE vehicle (
    id INT PRIMARY KEY AUTO_INCREMENT,
    id_tag VARCHAR(50) NOT NULL,
    vid_number VARCHAR(100) NOT NULL UNIQUE,

    CONSTRAINT fk_vehicle_id_tag
        FOREIGN KEY (id_tag) REFERENCES ocpp_tag(id_tag)
        ON DELETE CASCADE
        ON UPDATE CASCADE
);

-- Create rfid_card table
CREATE TABLE rfid_card (
    id INT PRIMARY KEY AUTO_INCREMENT,
    id_tag VARCHAR(50) NOT NULL,
    ac_tag VARCHAR(100) UNIQUE,
    dc_tag VARCHAR(100) UNIQUE,

    CONSTRAINT fk_rfid_card_id_tag
        FOREIGN KEY (id_tag) REFERENCES ocpp_tag(id_tag)
        ON DELETE CASCADE
        ON UPDATE CASCADE
);
