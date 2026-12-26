package dev.linjian.peek;

public final class CandidateUploadPolicyTest {
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        check(CandidateUploadPolicy.isRetryableType("morning_return_candidate"));
        check(CandidateUploadPolicy.isRetryableType("late_night_active_candidate"));
        check(!CandidateUploadPolicy.isRetryableType("casual_random_candidate"));
        for (int status : new int[]{0,502,503,504})
            check(CandidateUploadPolicy.mayRetry(true,0,status,500,1000,10000));
        for (int status : new int[]{200,202,301,401,403,429,500})
            check(!CandidateUploadPolicy.mayRetry(true,0,status,500,1000,10000));
        check(!CandidateUploadPolicy.mayRetry(false,0,503,500,1000,10000));
        check(!CandidateUploadPolicy.mayRetry(true,1,503,500,1000,10000));
        check(!CandidateUploadPolicy.mayRetry(true,0,503,15001,1000,10000));
        check(!CandidateUploadPolicy.mayRetry(true,0,503,500,1000,2250));
    }
}
