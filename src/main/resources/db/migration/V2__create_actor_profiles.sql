CREATE TABLE riders (
    id UUID PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    capacity INTEGER NOT NULL CHECK (capacity > 0),
    active_count INTEGER NOT NULL DEFAULT 0,
    lat DOUBLE PRECISION,
    lng DOUBLE PRECISION,
    CONSTRAINT riders_active_count_within_capacity
        CHECK (active_count >= 0 AND active_count <= capacity),
    CONSTRAINT riders_coordinates_valid
        CHECK (
            (lat IS NULL AND lng IS NULL)
            OR (lat IS NOT NULL AND lng IS NOT NULL
                AND lat BETWEEN -90 AND 90 AND lng BETWEEN -180 AND 180)
        )
);

CREATE TABLE restaurants (
    id UUID PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    lat DOUBLE PRECISION,
    lng DOUBLE PRECISION,
    CONSTRAINT restaurants_coordinates_valid
        CHECK (
            (lat IS NULL AND lng IS NULL)
            OR (lat IS NOT NULL AND lng IS NOT NULL
                AND lat BETWEEN -90 AND 90 AND lng BETWEEN -180 AND 180)
        )
);
