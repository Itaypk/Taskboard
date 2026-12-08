import { describe, expect, it } from 'vitest';
import { instanceDigestDeliveries, offeredDeliveries } from './deliveryOptions';

describe('instanceDigestDeliveries', () => {
    it('offers only the channels the instance has', () => {
        expect(instanceDigestDeliveries({ telegramBot: true, email: true })).toEqual(['OFF', 'TELEGRAM', 'EMAIL']);
        expect(instanceDigestDeliveries({ telegramBot: false, email: true })).toEqual(['OFF', 'EMAIL']);
        expect(instanceDigestDeliveries({ telegramBot: false, email: false })).toEqual(['OFF']);
    });
});

describe('offeredDeliveries', () => {
    it('leaves out what the instance can’t deliver', () => {
        expect(offeredDeliveries({ email: false, calendarFeed: false }, 'NONE')).toEqual(['NONE']);
        expect(offeredDeliveries({ email: true, calendarFeed: false }, 'NONE')).toEqual(['NONE', 'EMAIL']);
    });

    it('keeps the current mode so it can be switched away from', () => {
        expect(offeredDeliveries({ email: false, calendarFeed: false }, 'FEED')).toEqual(['NONE', 'FEED']);
    });
});
