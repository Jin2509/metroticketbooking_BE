package com.metroticket_api.external.facility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.metroticket_api.metro.station.Station;
import com.metroticket_api.metro.station.StationService;

class FacilityServiceTest {

    private FacilityProvider provider;
    private FacilityService service;

    @BeforeEach
    void setUp() {
        provider = mock(FacilityProvider.class);
        StationService stations = mock(StationService.class);
        Station station = mock(Station.class);
        when(stations.getById(1L)).thenReturn(station);
        when(station.getLatitude()).thenReturn(new BigDecimal("10.7700"));
        when(station.getLongitude()).thenReturn(new BigDecimal("106.6900"));
        service = new FacilityService(provider, stations);
    }

    @Test
    void allCategoriesUseOneProviderCallAndSpreadResultsAcrossCategories() {
        List<FacilityFeature> features = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            features.add(feature("food-" + i, "catering.cafe", 0.0001 * (i + 1)));
        }
        features.add(feature("pharmacy", "healthcare.pharmacy", 0.0030));
        features.add(feature("atm", "service.financial.atm", 0.0020));
        when(provider.getNearbyFacilities(any(), any(), eq(500), isNull(), anyInt())).thenReturn(features);

        List<FacilityDto> facilities = service.getNearbyFacilities(1L, null, 500);

        verify(provider, times(1)).getNearbyFacilities(any(), any(), anyInt(), any(), anyInt());
        assertThat(facilities).extracting(FacilityDto::category)
                .contains(FacilityCategory.FOOD, FacilityCategory.HEALTH, FacilityCategory.BANK);
        assertThat(facilities).extracting(FacilityDto::distanceMeters).isSorted();
    }

    @Test
    void idsAreTheProviderPlaceIdsAndStayTheSameAcrossCategoryFilters() {
        FacilityFeature cafe = feature("place-cafe", "catering.cafe", 0.0010);
        when(provider.getNearbyFacilities(any(), any(), anyInt(), isNull(), anyInt())).thenReturn(List.of(cafe));
        when(provider.getNearbyFacilities(any(), any(), anyInt(), eq(FacilityCategory.FOOD), anyInt()))
                .thenReturn(List.of(cafe));

        FacilityDto fromAll = service.getNearbyFacilities(1L, null, 500).get(0);
        FacilityDto fromFood = service.getNearbyFacilities(1L, FacilityCategory.FOOD, 500).get(0);

        assertThat(fromAll.id()).isEqualTo("place-cafe").isEqualTo(fromFood.id());
        assertThat(fromAll.key()).isEqualTo("FACILITY:place-cafe");
        assertThat(fromAll.subCategory()).isEqualTo("catering.cafe");
    }

    @Test
    void categoryFilterKeepsPlacesThatAlsoBelongToAHigherPriorityCategory() {
        FacilityFeature supermarket = new FacilityFeature("mart", "Siêu thị", new BigDecimal("10.7705"),
                new BigDecimal("106.6900"), List.of("commercial.supermarket", "catering.fast_food"), null);
        when(provider.getNearbyFacilities(any(), any(), anyInt(), eq(FacilityCategory.SHOP), anyInt()))
                .thenReturn(List.of(supermarket));

        assertThat(service.getNearbyFacilities(1L, FacilityCategory.SHOP, 500))
                .extracting(FacilityDto::category).containsExactly(FacilityCategory.SHOP);
    }

    @Test
    void resultsAreSortedByDistanceAndOutsideRadiusIsDropped() {
        when(provider.getNearbyFacilities(any(), any(), anyInt(), eq(FacilityCategory.FOOD), anyInt()))
                .thenReturn(List.of(
                        feature("far", "catering.cafe", 0.0040),
                        feature("near", "catering.cafe", 0.0005),
                        feature("outside", "catering.cafe", 0.0100),
                        feature("near", "catering.cafe", 0.0005)));

        assertThat(service.getNearbyFacilities(1L, FacilityCategory.FOOD, 500))
                .extracting(FacilityDto::id).containsExactly("near", "far");
    }

    private static FacilityFeature feature(String placeId, String category, double latOffset) {
        return new FacilityFeature(placeId, placeId, new BigDecimal("10.7700").add(BigDecimal.valueOf(latOffset)),
                new BigDecimal("106.6900"), List.of(category), null);
    }
}
