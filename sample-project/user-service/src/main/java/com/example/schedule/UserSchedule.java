package com.example.schedule;

import com.example.service.UserService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class UserSchedule {

    @Autowired
    private UserService userService;

    @Scheduled(cron = "0 0 2 * * ?")
    public void dailyUserStats() {
        System.out.println("Running daily user stats...");
        int count = UserService.getStaticCounter();
        System.out.println("Today's user count: " + count);
    }

    @Scheduled(fixedDelay = 300000)
    public void refreshUserData() {
        System.out.println("Refreshing user data...");
    }
}
