package com.metroticket_api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.context.ActiveProfiles;

import com.metroticket_api.payment.PaymentOrderService;
import com.metroticket_api.security.TokenService;
import com.metroticket_api.ticket.TicketService;

@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class MetroticketApiApplicationTests {

	@Autowired
	ApplicationContext context;

	@Test
	void contextLoadsWithSecurityAndCoreServices() {
		assertThat(context.getBeansOfType(SecurityFilterChain.class)).hasSize(1);
		assertThat(context.getBean(TokenService.class)).isNotNull();
		assertThat(context.getBean(TicketService.class)).isNotNull();
		assertThat(context.getBean(PaymentOrderService.class)).isNotNull();
	}

}
