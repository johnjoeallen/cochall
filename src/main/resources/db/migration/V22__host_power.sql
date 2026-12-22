-- Whether an administrator may power the host off, and what is needed to wake it again: its network card's
-- address, and another host on the same network that can send the wake packet.
ALTER TABLE host ADD COLUMN power_off boolean NOT NULL DEFAULT false;
ALTER TABLE host ADD COLUMN mac_address varchar(17);
ALTER TABLE host ADD COLUMN wake_via uuid REFERENCES host (id) ON DELETE SET NULL;
