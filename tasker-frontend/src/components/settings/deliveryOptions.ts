import type { CalendarDelivery } from '../../api';
import type { PublicConfig } from '../../publicConfig';
import type { DailyDigestChannel } from '../../types';

/**
 * Which delivery choices Settings offers, given what the instance can send. A channel the
 * instance lacks isn't offered at all (the user can't fix that); one the user hasn't set up yet
 * (Telegram not linked, email not verified) is offered but disabled, with a hint.
 */
type InstanceDelivery = PublicConfig['delivery'];

/** One picker for the digest: off, or the channel it goes to. */
export type DigestDelivery = 'OFF' | DailyDigestChannel;
const DIGEST_DELIVERIES: DigestDelivery[] = ['OFF', 'TELEGRAM', 'EMAIL'];

/** The digest channels this instance has. A stored choice outside them reads as Off: nothing would be sent. */
export function instanceDigestDeliveries(instance: Pick<InstanceDelivery, 'telegramBot' | 'email'>): DigestDelivery[] {
    return DIGEST_DELIVERIES.filter(option =>
        option === 'OFF' || (option === 'TELEGRAM' ? instance.telegramBot : instance.email));
}

const CALENDAR_DELIVERIES: CalendarDelivery[] = ['NONE', 'EMAIL', 'FEED'];

/**
 * The calendar modes this instance can deliver: invitations need email, a subscription needs an
 * address calendar services can poll. The current mode always stays listed, so it can be left.
 */
export function offeredDeliveries(
    instance: Pick<InstanceDelivery, 'email' | 'calendarFeed'>,
    current: CalendarDelivery,
): CalendarDelivery[] {
    return CALENDAR_DELIVERIES.filter(option =>
        option === 'NONE' || option === current || (option === 'EMAIL' ? instance.email : instance.calendarFeed));
}
