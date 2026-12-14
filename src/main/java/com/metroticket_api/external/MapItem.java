package com.metroticket_api.external;

import java.math.BigDecimal;

import com.metroticket_api.external.bus.BusStopDto;
import com.metroticket_api.external.facility.FacilityDto;
import com.metroticket_api.metro.station.Station;

/**
 * Một điểm hiển thị trên bản đồ, dùng chung cho API "quanh ga" và chatbot.
 *
 * <p>{@code key} = {@code TYPE:id} và ổn định; frontend dùng nó để tìm marker. {@code latitude/longitude}
 * là WGS84 (Leaflet: {@code [latitude, longitude]}; Mapbox/GeoJSON: {@code [longitude, latitude]}).
 */
public record MapItem(
        Type type,
        String key,
        String id,
        String name,
        BigDecimal latitude,
        BigDecimal longitude,
        Double distanceMeters,
        String category,
        String subtitle) {

    public enum Type { STATION, FACILITY, BUS_STOP, PLACE }

    public static MapItem station(Station station, Double distanceMeters) {
        String id = station.getCode() != null ? station.getCode() : String.valueOf(station.getId());
        return new MapItem(Type.STATION, "STATION:" + id, id, station.getNameStation(), station.getLatitude(),
                station.getLongitude(), distanceMeters, null, station.getDistrict());
    }

    public static MapItem facility(FacilityDto facility) {
        return new MapItem(Type.FACILITY, facility.key(), facility.id(), facility.name(), facility.latitude(),
                facility.longitude(), facility.distanceMeters(),
                facility.category() == null ? null : facility.category().name(), facility.address());
    }

    public static MapItem busStop(BusStopDto stop) {
        String routes = stop.routes().isEmpty() ? null : "Tuyến: " + String.join(", ", stop.routes());
        return new MapItem(Type.BUS_STOP, stop.key(), stop.stopId(), stop.name(), stop.latitude(),
                stop.longitude(), stop.distanceMeters(), null, routes);
    }

    public static MapItem place(String name, String address, BigDecimal latitude, BigDecimal longitude) {
        String id = latitude.stripTrailingZeros().toPlainString() + "," + longitude.stripTrailingZeros().toPlainString();
        return new MapItem(Type.PLACE, "PLACE:" + id, id, name, latitude, longitude, null, null, address);
    }
}
