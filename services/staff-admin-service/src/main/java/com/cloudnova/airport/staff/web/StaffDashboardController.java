package com.cloudnova.airport.staff.web;

import com.cloudnova.airport.contracts.platform.StaffRole;
import com.cloudnova.airport.staff.config.StaffOidcClientConfig;
import com.cloudnova.airport.staff.domain.AirportEntity;
import com.cloudnova.airport.staff.domain.StaffMembershipEntity;
import com.cloudnova.airport.staff.service.AirportAdminService;
import com.cloudnova.airport.staff.service.StaffFlightClient;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Controller
public class StaffDashboardController {

    private final AirportAdminService admin;
    private final StaffFlightClient flights;
    private final ClientRegistrationRepository registrations;

    public StaffDashboardController(AirportAdminService admin,
                                    StaffFlightClient flights,
                                    ClientRegistrationRepository registrations) {
        this.admin = admin;
        this.flights = flights;
        this.registrations = registrations;
    }

    @GetMapping("/")
    public String home() {
        return "redirect:/dashboard";
    }

    @GetMapping("/login")
    public String login(Model model) {
        model.addAttribute("loginEnabled",
                registrations.findByRegistrationId(StaffOidcClientConfig.REGISTRATION_ID) != null);
        return "login";
    }

    @GetMapping("/dashboard")
    public String dashboard(Authentication authentication,
                            HttpServletResponse response,
                            Model model) {
        String subject = StaffAuthentication.subject(authentication);
        List<AirportView> airports = new ArrayList<>();
        for (StaffMembershipEntity membership
                : admin.membershipsFor(subject, StaffRole.VIEWER.name())) {
            admin.requireRole(subject, membership.getTenantId(), StaffRole.VIEWER.name());
            AirportEntity airport = admin.airport(membership.getTenantId()).orElse(null);
            if (airport == null) {
                continue;
            }
            StaffFlightClient.FlightResult result = flights.recentFlights(membership.getTenantId());
            airports.add(new AirportView(airport.getName(), airport.getIata(),
                    membership.getTenantId(), membership.getRole(), result.flights(),
                    result.unavailable()));
        }
        if (airports.isEmpty()) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            return "access-denied";
        }
        model.addAttribute("airports", airports);
        return "dashboard";
    }

    public record AirportView(String name, String iata, String tenantId, String role,
                              List<Map<String, Object>> flights, boolean unavailable) {
    }
}
