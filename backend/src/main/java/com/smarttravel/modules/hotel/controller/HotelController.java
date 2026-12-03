package com.smarttravel.modules.hotel.controller;

import com.smarttravel.common.response.ApiResponse;
import com.smarttravel.modules.hotel.dto.SemanticHotelSearchResponse;
import com.smarttravel.modules.hotel.model.Hotel;
import com.smarttravel.modules.hotel.model.RoomType;
import com.smarttravel.modules.hotel.service.HotelService;
import com.smarttravel.modules.hotel.service.SemanticHotelSearchService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;

/**
 * REST controller for hotel search and room selection.
 */
@RestController
@RequestMapping({"/api/v1/hotels", "/v1/hotels"})
@Tag(name = "Hotels", description = "Hotel catalog, search, and room selection")
public class HotelController {

    private final HotelService hotelService;
    private final SemanticHotelSearchService semanticHotelSearchService;

    public HotelController(HotelService hotelService) {
        this(hotelService, null);
    }

    @Autowired
    public HotelController(HotelService hotelService,
                           @Autowired(required = false) SemanticHotelSearchService semanticHotelSearchService) {
        this.hotelService = hotelService;
        this.semanticHotelSearchService = semanticHotelSearchService;
    }

    @Operation(summary = "Semantic AI hotel search and reranking via MongoDB Atlas Voyage AI")
    @GetMapping("/semantic-search")
    public ResponseEntity<ApiResponse<SemanticHotelSearchResponse>> semanticSearchHotels(
            @RequestParam String query,
            @RequestParam(required = false) String city,
            @RequestParam(required = false) String airportCode,
            @RequestParam(required = false) Integer minStars,
            @RequestParam(required = false) BigDecimal maxPrice,
            @RequestParam(defaultValue = "false") boolean only360,
            @RequestParam(defaultValue = "12") int limit,
            HttpServletRequest httpRequest) {
        if (semanticHotelSearchService == null) {
            return ResponseEntity.ok(ApiResponse.success("Semantic hotel search unavailable",
                    new SemanticHotelSearchResponse(query, "UNAVAILABLE", false, null, null, 0, 0L, java.util.List.of())));
        }
        String clientKey = resolveClientRateKey(httpRequest);
        SemanticHotelSearchResponse response = semanticHotelSearchService.searchAndRerank(
                query, city, airportCode, minStars, maxPrice, only360, limit, clientKey
        );
        return ResponseEntity.ok(ApiResponse.success("Semantic hotel search completed", response));
    }

    private static String resolveClientRateKey(HttpServletRequest request) {
        if (request == null) {
            return "unknown";
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            return (comma > 0 ? forwarded.substring(0, comma) : forwarded).trim();
        }
        return request.getRemoteAddr() != null ? request.getRemoteAddr() : "unknown";
    }

    @Operation(summary = "Search hotels by city, airport, stars, and/or price")
    @GetMapping({"", "/search"})
    public ResponseEntity<ApiResponse<Page<Hotel>>> searchHotels(
            @RequestParam(required = false) String city,
            @RequestParam(required = false) String airportCode,
            @RequestParam(required = false) Integer minStars,
            @RequestParam(required = false) BigDecimal maxPrice,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {

        Pageable pageable = PageRequest.of(page, Math.min(size, 50));
        Page<Hotel> hotels = hotelService.searchHotels(city, airportCode, minStars, maxPrice, pageable);
        return ResponseEntity.ok(ApiResponse.success("Hotels retrieved", hotels));
    }

    @Operation(summary = "Get hotel details by ID")
    @GetMapping("/{hotelId}")
    public ResponseEntity<ApiResponse<Hotel>> getHotel(@PathVariable String hotelId) {
        Hotel hotel = hotelService.getHotelById(hotelId);
        return ResponseEntity.ok(ApiResponse.success("Hotel retrieved", hotel));
    }

    @Operation(summary = "Get all room types for a hotel")
    @GetMapping("/{hotelId}/rooms")
    public ResponseEntity<ApiResponse<List<RoomType>>> getRoomTypes(@PathVariable String hotelId) {
        List<RoomType> rooms = hotelService.getRoomTypes(hotelId);
        return ResponseEntity.ok(ApiResponse.success("Room types retrieved", rooms));
    }

    @Operation(summary = "Get a specific room type")
    @GetMapping("/{hotelId}/rooms/{roomTypeId}")
    public ResponseEntity<ApiResponse<RoomType>> getRoomType(
            @PathVariable String hotelId,
            @PathVariable String roomTypeId) {
        RoomType room = hotelService.getRoomType(hotelId, roomTypeId);
        return ResponseEntity.ok(ApiResponse.success("Room type retrieved", room));
    }

    @Operation(summary = "Hold a room (admin/internal operations only)")
    @PostMapping("/{hotelId}/rooms/{roomTypeId}/hold")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<ApiResponse<RoomType>> holdRoom(
            @PathVariable String hotelId,
            @PathVariable String roomTypeId,
            @RequestParam(defaultValue = "1") int roomCount,
            Authentication authentication) {
        RoomType held = hotelService.holdRoom(hotelId, roomTypeId, roomCount);
        return ResponseEntity.ok(ApiResponse.success("Room held successfully", held));
    }

    @Operation(summary = "Release a held room (admin/internal operations only)")
    @PostMapping("/{hotelId}/rooms/{roomTypeId}/release")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<ApiResponse<Void>> releaseRoom(
            @PathVariable String hotelId,
            @PathVariable String roomTypeId,
            @RequestParam(defaultValue = "1") int roomCount,
            Authentication authentication) {
        hotelService.releaseRoom(hotelId, roomTypeId, roomCount);
        return ResponseEntity.ok(ApiResponse.success("Room released successfully"));
    }
}
